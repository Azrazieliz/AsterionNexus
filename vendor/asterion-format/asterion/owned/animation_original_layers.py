"""Acquire editable E04 compositing layers from independently authorized renders.

The alpha pixels are the segmentation. Rest surfaces follow their exact
half-pixel ownership boundaries; the actual published composite is reopened
to verify the complete projected result. Occluded paint enters a retained native
plane only if it exists in a separately authorized original, and no new
canonical identity is assigned.
"""
from __future__ import annotations

import math
from hashlib import sha256

from .animation_feature_tracking_native import checked_feature_tracks, pin_feature_tracks
from .animation_material_registration_native import _pin, _read_capture
from .contracts import OwnedFault


def _fail(detail):
    raise OwnedFault("unresolved_original_planar_layers",detail)


def _records(formation, actual, authorized, name):
    key=formation.get("evidenceRoot") if isinstance(formation,dict) else None
    if not isinstance(key,str) or key not in authorized or key not in actual or _pin(actual[key])!=formation:
        _fail("Original layer enrollment is missing its exact authorized "+name)
    return actual[key]


def _observed_feature(row,layer,budget):
    patch=row["observedOriginalPatch"]
    channels,side,_=patch["shape"]
    r=row["patchRadius"]
    px,py=row["firstFramePixel"]
    budget.charge(work=side*side*6)
    if channels!=3 or any(int(layer[y,x,3])!=255 for y in range(py-r,py+r+1) for x in range(px-r,px+r+1)):
        _fail("A registered articulation feature is not directly visible in this actual full-opacity layer")
    samples=patch["samples"]
    for k in range(3):
        for dy in range(side):
            for dx in range(side):
                # The same normalized source patch used by the independent
                # native feature tracker. No fitted point may leave the
                # actual observed alpha island or change color provenance.
                true_value=int(layer[py-r+dy,px-r+dx,k])/127.5-1.
                if abs(true_value-samples[(k*side+dy)*side+dx])>2.e-7:
                    _fail("The measured articulation landmark disagrees with the original layer raster")
    return px,py


def _signature(row,maximum):
    # Half-pixel margins expressed as doubled integers: centre x occupies
    # [2*x - 1, 2*x + 1]. Adjacent occupied centres share a true boundary.
    runs=[]
    begin=None
    for x,value in enumerate(row):
        if value and begin is None:
            begin=2*x-1
        if not value and begin is not None:
            if len(runs)>=maximum:
                _fail("Original row fragmentation exceeds the admitted editable topology")
            runs.append((begin,2*x-1))
            begin=None
    if begin is not None:
        if len(runs)>=maximum:
            _fail("Original row fragmentation exceeds the admitted editable topology")
        runs.append((begin,2*len(row)-1))
    return tuple(runs)


def _bands(alpha,pins,budget,memory):
    height,width=alpha.shape
    out=[]
    start=-1
    last=None
    guide={2*y for _,y in pins}
    minimum=0
    def emit(a,z,runs):
        nonlocal minimum
        minimum+=2*len(runs)
        if minimum>memory:
            _fail("Original silhouette components exceed the admitted editable surface topology")
        out.append((a,z,runs))
    # Most real silhouette rows share runs. A stable band keeps the generic
    # renderer on a compact geometry even at full image resolution.
    for y,row in enumerate(alpha):
        budget.charge(work=width)
        runs=_signature(row,memory//2)
        top=2*y-1
        if runs!=last:
            if last:
                emit(start,top,last)
            start=top
            last=runs
        if 2*y in guide and last:
            emit(start,2*y,last)
            start=2*y
        if len(out)>memory:
            _fail("Exact original segmentation exceeds the admitted editable band population")
    if last:
        emit(start,2*height-1,last)
    return out


def _mesh(alpha,pins,limits,budget):
    bands=_bands(alpha,pins,budget,limits["triangles"])
    if not bands:
        _fail("An enrolled artwork layer contains no independently observed paint")
    vertices=[];faces=[];index={}
    guide=(pins[0],pins[1]) if pins else None
    if guide:
        ax,ay=guide[0];tx,ty=guide[1]
        dx,dy=tx-ax,ty-ay
        squared=dx*dx+dy*dy
        if not squared:
            _fail("Measured attachment and tip do not define a material direction")
        length=math.sqrt(squared)
        basis=[[dx/length,dy/length],[-dy/length,dx/length]]
    else:
        basis=[[1.,0.],[0.,1.]]
    by_y={}
    for x,y in pins:
        by_y.setdefault(2*y,set()).add(2*x)

    def vertex(x,y):
        key=x,y
        i=index.get(key)
        if i is None:
            i=len(vertices)
            if i>=limits["points"]:
                _fail("Exact observed layers exceed the signed editable vertex complexity")
            index[key]=i
            x=x/2.;y=y/2.
            coordinate=min(1.,max(0.,((x-ax)*dx+(y-ay)*dy)/squared)) if guide else 0.
            vertices.append({"position":[x,y],"coordinate":coordinate})
        return i

    def append(a,b,c):
        if len(faces)>=limits["triangles"]:
            _fail("Exact observed original layers exceed the signed triangle population")
        budget.charge(work=16)
        faces.append([a,b,c])

    def endpoints(runs):
        return {x for group in runs for x in group}

    for n,(top,bottom,runs) in enumerate(bands):
        above=bands[n-1][2] if n and bands[n-1][1]==top else ()
        below=bands[n+1][2] if n+1<len(bands) and bands[n+1][0]==bottom else ()
        upper=endpoints(above)|by_y.get(top,set())
        lower=endpoints(below)|by_y.get(bottom,set())
        budget.charge(work=(len(upper)+len(lower)+len(runs))*4)
        for left,right in runs:
            xs=sorted({left,right,*(v for v in upper if left<v<right)})
            zs=sorted({left,right,*(v for v in lower if left<v<right)})
            a=[vertex(x,top) for x in xs];d=[vertex(x,bottom) for x in zs]
            i=j=0
            # Exact monotone zipper, including straight-edge anchor points.
            # Neighbour bands share every actual break vertex, not T-junctions.
            while i+1<len(a) or j+1<len(d):
                if j+1==len(d) or i+1<len(a) and xs[i+1]<=zs[j+1]:
                    append(a[i],a[i+1],d[j]);i+=1
                else:
                    append(a[i],d[j+1],d[j]);j+=1
    landmarks=[]
    if guide:
        for x,y in guide:
            if (2*x,2*y) not in index:
                _fail("Measured articulation position is outside reconstructed observed support")
            landmarks.append(index[(2*x,2*y)])
    return vertices,faces,landmarks,{"basis":basis,"layout":"columns"}


def _scope(value,actual):
    fields={"schema","revision","evidence","layouts","maximumOriginalBytes","maximumPixels"}
    if isinstance(value,dict) and "maximumRetainedPlaneBytes" in value:
        fields.add("maximumRetainedPlaneBytes")
        limit=value["maximumRetainedPlaneBytes"]
        if type(limit) is not int or not 1<=limit<=128<<20:
            _fail("Actual separately observed layer retention needs a signed positive byte grant")
    if (not isinstance(value,dict) or set(value)!=fields
            or value["schema"]!="asterion.native-registered-original-layer-acquisition/1"
            or not isinstance(value["revision"],str) or not value["revision"] or value["revision"]=="self"
            or not isinstance(value["evidence"],list) or not 1<=len(value["evidence"])<=4096
            or any(not isinstance(r,str) or r not in actual for r in value["evidence"])
            or len(set(value["evidence"]))!=len(value["evidence"])
            or not isinstance(value["layouts"],list) or not 1<=len(value["layouts"])<=64
            or any(not isinstance(r,str) or r not in value["evidence"] for r in value["layouts"])
            or len(set(value["layouts"]))!=len(value["layouts"])
            or type(value["maximumOriginalBytes"]) is not int or not 33<=value["maximumOriginalBytes"]<=32<<20
            or type(value["maximumPixels"]) is not int or not 1<=value["maximumPixels"]<=16_777_216):
        _fail("Original E04 layers need bounded current evidence and source permissions")
    return set(value["evidence"])


def _layout(record):
    native=record.get("native")
    row=native.get("originalArtworkLayerLayout") if isinstance(native,dict) else None
    fields={"schema","derivative","partition","observationKind","extent","compositeOriginal","layers"}
    schemas=("asterion.native-observed-original-artwork-layers/1","asterion.native-observed-original-artwork-layers/2",
        "asterion.native-observed-original-artwork-layers/3")
    variant=row.get("schema") if isinstance(row,dict) else None
    overlap=variant in schemas[1:]
    if overlap:
        fields.add("blend")
    observation="inverse-composited-material-and-original-rgba-planes" if variant==schemas[2] else "separate-original-rgba-compositing-layers"
    if (record.get("mime")!="application/asterion-native+json" or not isinstance(row,dict)
            or set(row)!=fields or variant not in schemas or row["derivative"]!="E04"
            or overlap and row["blend"]!="rgba8-srgb-straight-over-round-even"
            or row["partition"]!="protected-independent" or row["observationKind"]!=observation
            or not isinstance(row["extent"],list) or len(row["extent"])!=2 or any(type(v) is not int or v<=0 for v in row["extent"])
            or not isinstance(row["layers"],list) or not row["layers"]):
        _fail("No original-layer calibration attests to the exact observed compositing inputs")
    return row


def _capture_inverse_matte(contract,actual,allowed,value,source_roots,source_digests,budget):
    from .animation_inverse_alpha import inverse_alpha_matte
    keys={"schema","registration","fit","holdout","maximumCandidatesPerPixel"}
    schema=contract.get("schema") if isinstance(contract,dict) else None
    partial=schema=="asterion.native-calibrated-original-alpha-matte/2"
    if partial:
        keys.add("minimumKnownMaterialCoverage")
    if (not isinstance(contract,dict) or set(contract)!=keys
            or schema not in ("asterion.native-calibrated-original-alpha-matte/1","asterion.native-calibrated-original-alpha-matte/2")
            or contract["registration"]!="same-canvas-exact-byte-lattice"
            or not isinstance(contract["fit"],list) or not 2<=len(contract["fit"])<=8
            or type(contract["maximumCandidatesPerPixel"]) is not int or not 1<=contract["maximumCandidatesPerPixel"]<=256):
        _fail("Inverse artwork layers require independently calibrated registered composite/backdrop pairs")
    minimum_known=contract.get("minimumKnownMaterialCoverage")
    if partial and (type(minimum_known) not in (int,float) or not math.isfinite(minimum_known) or not 0<minimum_known<=1):
        _fail("Partial inverse material requires a positive enrolled held-out verified sample coverage")
    requested=[*contract["fit"],contract["holdout"]]
    inputs=[];pins=[];occupied=0
    try:
        for row in requested:
            if not isinstance(row,dict) or set(row)!={"composite","opaqueBackground"}:
                _fail("Inverse artwork layer must identify both original members of every pair")
            vessels=[];evidence={}
            for name in ("composite","opaqueBackground"):
                original=_records(row[name],actual,allowed,"inverse compositing "+name)
                if original["root"] in source_roots or original["sha256"] in source_digests:
                    _fail("Inverse matte fit and held-out originals must be distinct from each other and the active flattened artwork")
                source_roots.add(original["root"]);source_digests.add(original["sha256"])
                decoded,live=_read_capture(original,value["maximumOriginalBytes"],value["maximumPixels"],budget)
                occupied+=live
                vessels.append(decoded);evidence[name]=_pin(original)
            inputs.append(vessels);pins.append(evidence)
        pixels,retained,counts=inverse_alpha_matte(inputs[:-1],inputs[-1],contract["maximumCandidatesPerPixel"],budget,
            minimum_known=minimum_known)
    finally:
        inputs.clear()
        if 'vessels' in locals():
            vessels.clear()
        if 'decoded' in locals():
            del decoded
        budget.release(occupied)
    try:
        size=pixels.shape[0]*pixels.shape[1]*4
        budget.charge(work=size)
        actual_partial=counts["unknownMaterialTexels"]>0
        identity=sha256(b"asterion-e04-independent-inverse-composited-rgba8-partial/2\0" if actual_partial else
            b"asterion-e04-independent-inverse-composited-rgba8/1\0")
        identity.update(pixels.shape[0].to_bytes(8,"little"))
        identity.update(pixels.shape[1].to_bytes(8,"little"))
        identity.update(memoryview(pixels))
        proof={"schema":"asterion.native-independent-inverse-composited-layer/1","derivedSha256":identity.hexdigest(),
               "fitEvidence":pins[:-1],"heldOutEvidence":pins[-1],"observedOriginalPixels":False,**counts,
               "fitStatus":"unique-support-partial-rgba8" if actual_partial else "unique-rgba8-before-holdout",
               "heldOutStatus":"exact-known-material-and-compatible-unknown-support" if actual_partial else "exact-independent-composite"}
        return pixels,retained,proof
    except BaseException:
        budget.release(retained)
        raise


def _round_even_fraction(numerator,denominator):
    q,r=divmod(numerator,denominator)
    twice=2*r
    return q+int(twice>denominator or twice==denominator and (q&1)==1)


def _exact_composite_pixel(planes,x,y,budget):
    # Keep one shared integer denominator for actual opacity and the
    # three premultiplied digital color channels. Transparent samples do
    # nothing; an opaque sample wipes genuinely hidden lower influence.
    # This is exact even when the binary64 preview straddles a half tie.
    denominator=1;mass=0;color=[0,0,0]
    for plane in planes:
        budget.charge(work=64+(denominator.bit_length()+7)//8)
        x0,y0,w,h=plane["rect"]
        if not (x0<=x<x0+w and y0<=y<y0+h):
            continue
        address=((y-y0)*w+x-x0)*8
        packed=int(plane["rgbaHex"][address:address+8],16)
        a=packed&255
        if not a:
            continue
        rgb=[packed>>shift&255 for shift in (24,16,8)]
        if a==255:
            denominator=1;mass=1;color=rgb
            continue
        transmission=255-a
        weighted=a*denominator
        color=[p*transmission+f*weighted for p,f in zip(color,rgb,strict=True)]
        mass=mass*transmission+weighted
        denominator*=255
    return (0,0,0,0) if not mass else (
        *(_round_even_fraction(channel,mass) for channel in color),
        _round_even_fraction(255*mass,denominator))


def _verify_composite(raster,coverage,premult,planes,budget,uncertain=None):
    # Conservative forward error allowance for sums of positive bounded
    # source-over terms divided by nonzero coverage >= 1/255. Recheck
    # every mismatch and every potential half tie with exact integers.
    # Stripe buffering avoids a second full-canvas straight RGB image.
    import numpy as np
    height,width=coverage.shape
    rows=min(height,64,max(1,(1<<16)//width))
    binary64_guard=64*(len(planes)+1)*255**2*np.finfo(np.float64).eps
    stripe=width*rows*144+4096
    budget.charge(reserve=stripe)
    try:
        for first in range(0,height,rows):
            last=min(height,first+rows)
            budget.charge(work=(last-first)*width*52)
            alpha=coverage[first:last,:]
            normalized=np.empty((last-first,width,4),dtype=np.float64)
            normalized[:,:,3]=alpha*255.
            colors=normalized[:,:,:3]
            np.divide(premult[first:last,:,:],alpha[:,:,None],out=colors,where=alpha[:,:,None]>0.)
            colors[alpha==0.]=0.
            colors*=255.
            fraction=normalized-np.floor(normalized)
            expected=raster[first:last,:,:]
            visible=alpha>0.
            mismatch=np.rint(normalized)!=expected
            mismatch[:,:,:3]&=visible[:,:,None]
            boundary=np.abs(fraction-.5)<=binary64_guard
            check=(mismatch|boundary).any(axis=2)
            if uncertain is not None:
                check&=~uncertain[first:last,:]
            check=np.argwhere(check)
            for y,x in check:
                row=first+int(y);col=int(x)
                exact=_exact_composite_pixel(planes,col,row,budget)
                wanted=raster[row,col]
                if exact[3]!=int(wanted[3]) or exact[3]>0 and exact[:3]!=tuple(int(v) for v in wanted[:3]):
                    return False
    finally:
        budget.release(stripe)
    return True


def observed_artwork_layouts(value,actual,extent,channels,limits,budget):
    """Produce sealed artwork plans only for exactly replayed original layouts."""
    import numpy as np
    allowed=_scope(value,actual)
    _,height,width=extent
    outputs=[]
    completed=set()
    retained=0
    plane_bytes=0
    try:
        for identity in sorted(value["layouts"]):
            budget.charge(work=1)
            layout_record=actual[identity]
            layout=_layout(layout_record)
            if layout["extent"]!=[width,height]:
                continue
            inverse_layout=layout["schema"].endswith("/3")
            overlap=inverse_layout or layout["schema"].endswith("/2")
            if overlap and (channels!=4 or not value.get("maximumRetainedPlaneBytes")):
                _fail("Independently retained translucent planes need RGBA and a signed complete retention bound")
            original=_records(layout["compositeOriginal"],actual,allowed,"composited plate")
            sha=original["sha256"]
            if sha in completed or sha==layout_record["sha256"] or len(layout["layers"])>limits["regions"]:
                _fail("Artwork originals cannot have competing complete layouts or exceed the region scope")
            completed.add(sha)
            raster,occupied=_read_capture(original,value["maximumOriginalBytes"],value["maximumPixels"],budget)
            regions=[];pin_rows=[];native_landmarks=[];planes=[]
            try:
                if raster.shape[:2]!=(height,width):
                    _fail("Observed compositing layout is not registered to its claimed original canvas")
                count=width*height
                budget.charge(reserve=count*16,work=count*2)
                occupied+=count*16
                owned=np.zeros((height,width),dtype=bool)
                source_roots={identity,original["root"]}
                source_digests={layout_record["sha256"],sha}
                region_ids=set();depths=set();total_points=0
                layers=layout["layers"]
                if overlap:
                    if any(not isinstance(row,dict) or type(row.get("layer")) is not int for row in layers):
                        _fail("Exact original plane order is not admitted")
                    layers=sorted(layers,key=lambda row:row["layer"])
                    composite_mem=count*80
                    budget.charge(reserve=composite_mem)
                    occupied+=composite_mem
                    premult=np.zeros((height,width,3),dtype=np.float64)
                    coverage=np.zeros((height,width),dtype=np.float64)
                    uncertainty=np.zeros((height,width),dtype=bool)
                recovered=0
                for layer in layers:
                    budget.charge(work=1)
                    derived=inverse_layout and isinstance(layer,dict) and "inverseMatte" in layer
                    source_kind="inverseMatte" if derived else "original"
                    if (not isinstance(layer,dict) or set(layer)!={"id","role","layer",source_kind,"articulationFeatures"}
                            or any(not isinstance(layer[k],str) or not 0<len(layer[k].encode("utf-8"))<=limits["label_bytes"]
                                   for k in ("id","role")) or layer["id"] in region_ids
                            or type(layer["layer"]) is not int or not 0<=layer["layer"]<2**53 or layer["layer"] in depths):
                        _fail("Original layer requires its existing unique semantic identity and actual compositing order")
                    region_ids.add(layer["id"]);depths.add(layer["layer"])
                    if derived:
                        recovered+=1
                        pixels,live,proof=_capture_inverse_matte(layer["inverseMatte"],actual,allowed,value,source_roots,source_digests,budget)
                        plane_identity={"derivedSha256":proof["derivedSha256"],"inverseCompositing":proof}
                        if proof["unknownMaterialTexels"]:
                            plane_identity["partialMaterial"]=True
                        appearance_evidence=proof["heldOutEvidence"]["composite"]["mediaSha256"]
                    else:
                        direct=_records(layer["original"],actual,allowed,"render-layer original")
                        if direct["root"] in source_roots or direct["sha256"] in source_digests:
                            _fail("Composited plate, independent layer renders and scope calibration cannot be aliases")
                        source_roots.add(direct["root"]);source_digests.add(direct["sha256"])
                        pixels,live=_read_capture(direct,value["maximumOriginalBytes"],value["maximumPixels"],budget)
                        plane_identity={"sourceSha256":direct["sha256"],"originalEvidence":_pin(direct)}
                        appearance_evidence=direct["sha256"]
                    try:
                        if pixels.shape[:2]!=(height,width):
                            _fail("Actual render layer does not possess the exact shared authored canvas")
                        alpha=pixels[:,:,3]>0
                        partial_plane=plane_identity.get("partialMaterial",False)
                        if partial_plane:
                            from .animation_inverse_alpha import UNKNOWN_MATERIAL
                            unknown=(pixels==UNKNOWN_MATERIAL).all(axis=2)
                            alpha|=unknown
                        budget.charge(work=count*14)
                        if not alpha.any():
                            _fail("An independently enrolled original layer contains no observable paint")
                        if overlap:
                            input_alpha=pixels[:,:,3].astype(np.float64)/255.
                            premult*=1.-input_alpha[:,:,None]
                            premult+=pixels[:,:,:3]*(input_alpha[:,:,None]/255.)
                            coverage*=1.-input_alpha
                            coverage+=input_alpha
                            uncertainty&=pixels[:,:,3]!=255
                            if partial_plane:
                                uncertainty|=unknown
                                del unknown
                            xs=np.flatnonzero(alpha.any(axis=0));ys=np.flatnonzero(alpha.any(axis=1))
                            x0,x1=int(xs[0]),int(xs[-1])+1;y0,y1=int(ys[0]),int(ys[-1])+1
                            length=(x1-x0)*(y1-y0)*4
                            plane_bytes+=length
                            if plane_bytes>value["maximumRetainedPlaneBytes"]:
                                _fail("Authenticated native render planes exceed their aggregate source-byte grant")
                            budget.charge(work=count*32+length,reserve=length*4+1024)
                            retained+=length*4+1024
                            cropped=pixels[y0:y1,x0:x1,:].tobytes()
                            planes.append({"region":layer["id"],"layer":layer["layer"],"rect":[x0,y0,x1-x0,y1-y0],
                                "rgbaHex":cropped.hex(),**plane_identity})
                            del cropped,input_alpha
                        else:
                            if (owned&alpha).any() or np.any((pixels!=raster).any(axis=2)&alpha):
                                _fail("Independent view renders overlap or disagree with the actual produced composited pixels")
                            if channels==4:
                                # The verified composite already stores
                                # every actual isolated plate pixel. Keep
                                # only sparse native facet incidence and
                                # the original pin, not a second image.
                                budget.charge(work=count,reserve=1024)
                                retained+=1024
                                xs=np.flatnonzero(alpha.any(axis=0));ys=np.flatnonzero(alpha.any(axis=1))
                                x0,x1=int(xs[0]),int(xs[-1])+1;y0,y1=int(ys[0]),int(ys[-1])+1
                                planes.append({"region":layer["id"],"layer":layer["layer"],"rect":[x0,y0,x1-x0,y1-y0],
                                    "borrowVerifiedDisjointComposite":True,**plane_identity})
                        owned|=alpha
                        features=layer["articulationFeatures"]
                        if not isinstance(features,list) or len(features) not in (0,2):
                            _fail("An ordinary moving layer needs the paired original attachment and tip observations")
                        pins=[]
                        if features:
                            probes=checked_feature_tracks(features,extent)
                            pin_feature_tracks(probes,actual,allowed,channels)
                            for probe in probes:
                                feature_pin=probe["independentCalibration"]
                                if feature_pin["mediaSha256"] in source_digests or feature_pin["evidenceRoot"] in source_roots:
                                    _fail("Native feature calibration aliases an original image layer")
                                pins.append(_observed_feature(probe,pixels,budget))
                            if len({tuple(p) for p in pins})!=2:
                                _fail("Observed articulation anchors are not distinct physical locations")
                            pin_rows.extend(p["independentCalibration"] for p in probes)
                        # Dynamic allocation is bounded before material
                        # segmentation emits editable vertex and face state.
                        allocation=limits["points"]*640+limits["triangles"]*480
                        budget.charge(reserve=allocation)
                        try:
                            points,faces,landmarks,basis=_mesh(alpha,pins,limits,budget)
                            if landmarks:
                                native_landmarks.append({"region":layer["id"],"lengthAnchors":landmarks})
                            anchors=landmarks[:1]
                            total_points+=len(points)
                            if total_points>limits["total_points"]:
                                _fail("Actual original layout exceeds the aggregate native editable geometry limit")
                            payload={"id":layer["id"],"role":layer["role"],"points":points,"faces":faces,
                                "anchors":anchors,"localFrame":basis,"opacity":1.,"layer":layer["layer"],
                                "responseUnits":None,"stateLawUnits":None,"evidence":[layout_record["sha256"],appearance_evidence]}
                            keep=len(points)*544+len(faces)*384+len(anchors)*64+2048
                            budget.charge(reserve=keep)
                            retained+=keep
                            regions.append(payload)
                        finally:
                            budget.release(allocation)
                    finally:
                        del pixels
                        budget.release(live)
                if inverse_layout and not recovered:
                    _fail("An inverse-composited layout must contain a real independently fitted non-original plane")
                if np.any(owned!=(raster[:,:,3]>0)):
                    _fail("Claimed visible layers do not completely reproduce the actual composited original's alpha domain")
                if overlap:
                    if not _verify_composite(raster,coverage,premult,planes,budget,uncertainty):
                        _fail("Actual independently supplied layers do not reproduce the exact flattened composite under the signed blend law")
                    del premult,coverage,uncertainty
            finally:
                del raster
                budget.release(occupied)
            outputs.append({"artworkSha256":sha,"sourceAuthority":_pin(layout_record),
                "articulationPins":pin_rows,"retargetable":native_landmarks,"observedRenderPlanes":planes,"artwork":{"schema":"asterion.artwork-motion/1",
                    "regions":sorted(regions,key=lambda r:r["layer"]),"dynamics":None,"contacts":[],"correspondences":[]}})
        return outputs
    except BaseException:
        budget.release(retained)
        raise


def observed_layer_functions(layouts):
    """Connect ordinary identifiable live Motion roles to acquired geometry.

    The new path never overwrites an explicit artwork plan. A live driver
    whose actual native units, scope or working region are not established
    remains on the existing production mechanism rather than a guessed map.
    """
    from ..knowledge_providers import A, At, Both, C, Call, Either, Filter, G, L, Len, Map, Q, R, T, V, Merge, Range

    def all_of(source,predicate,name="item"):
        return Q("eq",Len(Filter(source,predicate,name)),Len(source))

    def kind(value,type_name):
        return G({"op":"match","value":value,"pattern":{"$var":"typed","$type":type_name}},"/matched")

    def as_point(row):
        return G(row,"/position",row)

    def locator(where):
        return R(kind=C("point"),index=where)

    # Actual Motion prototype and source fields were previously reopened
    # through artwork.sources. No user-provided substitute counts.
    field=V("field")
    driver=G(field,"/nativeDriver")
    role=G(driver,"/target")
    retarget=G(driver,"/retarget")
    regions=Filter(G(V("layout"),"/artwork/regions"),Q("eq",G(V("item"),"/role"),role))
    prototypes=Filter(G(V("observation"),"/prototypes"),Q("eq",G(V("item"),"/driver"),G(field,"/id")))
    records=G(At(V("prototypes"),C(0)),"/record/payload")
    landmarks=Filter(G(V("layout"),"/retargetable"),Q("eq",G(V("item"),"/region"),G(V("region"),"/id")))
    locators=Map(G(At(V("landmarks"),C(0)),"/lengthAnchors"),locator(V("item")))
    source_length=Call("style.norm",Call("style.sub",as_point(At(G(V("native"),"/points"),C(0))),
        as_point(At(G(V("native"),"/points"),C(1)))))
    receiver_length=Call("style.norm",Call("style.sub",
        as_point(At(G(V("region"),"/points"),G(At(V("locators"),C(0)),"/index"))),
        as_point(At(G(V("region"),"/points"),G(At(V("locators"),C(1)),"/index")))))
    units=G(field,"/units")
    effect=G(field,"/effect")
    uniform=Q("eq",G(driver,"/weightKnots",C(None)),C(None))
    scalar_supported=Both(Q("eq",G(retarget,"/dimension"),C(1)),Q("eq",G(retarget,"/valueKind"),C("scalar")),
        Q("eq",G(retarget,"/scaleBehavior"),C("invariant")),uniform,
        Either(Both(Q("eq",effect,C("opacity")),
                    Q("in",units,C(["1","ratio","unit","unitless","opacity","coverage","normalized","normalized-opacity","opacity-factor"]))),
            Both(Q("eq",effect,C("pigment")),Q("in",units,C(["linear-rgb","srgb-unit"])),
                Q("in",G(driver,"/appearanceOperator",C(None)),C(["add","multiply"])),
                Q("in",G(driver,"/appearanceBoundary",C(None)),C(["clamp","reject"])))))
    vector_supported=Both(Either(Q("eq",effect,C("displacement")),Both(Q("eq",effect,C("flow")),uniform)),
        Q("eq",units,C("px")),Q("eq",G(retarget,"/dimension"),C(2)),Q("eq",G(retarget,"/valueKind"),C("offset")),
        Either(Q("eq",G(retarget,"/scaleBehavior"),C("invariant")),
            Both(Q("eq",G(retarget,"/scaleBehavior"),C("length")),Q("eq",G(retarget,"/quantityKind"),C("length")))))
    common=R(driver=G(field,"/id"),region=G(V("region"),"/id"),sourceRecord=C(""),sourceRole=role,
        sourceUnits=units,receiverUnits=units,quantityUnitScale=C(1.),forceUnitScale=C(None),sourceStateLawUnits=C(None),
        positionUnitScale=C(1.),method=C("basis"),rows=C([]),targetPoints=C([]),evidence=G(V("region"),"/evidence"))
    scalar=Merge(common,R(sourceOrigin=C(None),receiverOrigin=C(None),sourceLengthAnchors=C([]),receiverLengthAnchors=C([])))
    bind_ready=L([("sourceLength",source_length),("receiverLength",receiver_length)],
        T(Both(Q("gt",V("sourceLength"),C(0.)),Q("gt",V("receiverLength"),C(0.))),
            L([("scale",A("div",V("receiverLength"),V("sourceLength")))],
                T(Both(Q("ge",V("scale"),At(G(retarget,"/admittedScale"),C(0))),
                       Q("le",V("scale"),At(G(retarget,"/admittedScale"),C(1)))),
                    Merge(common,R(sourceOrigin=locator(C(0)),receiverOrigin=At(V("locators"),C(0)),
                        sourceLengthAnchors=C([{"kind":"point","index":0},{"kind":"point","index":1}]),
                        receiverLengthAnchors=V("locators"))),C(None))),C(None)))
    vector=T(Both(Q("eq",G(V("native"),"/units"),C("px")),Q("eq",Len(V("landmarks")),C(1)),
            Q("eq",Len(G(V("native"),"/points",C([]))),C(2)),
            all_of(G(V("native"),"/points",C([])),Both(kind(as_point(V("item")),"array"),
                Q("eq",Len(as_point(V("item"))),C(2)),
                all_of(as_point(V("item")),kind(V("axis"),"number"),"axis")))),
        L([("locators",locators)],bind_ready),C(None))
    binding=L([("regions",regions),("prototypes",prototypes),("scalar",scalar_supported),("vector",vector_supported)],
        T(Both(Q("eq",Len(V("regions")),C(1)),Q("eq",Len(V("prototypes")),C(1)),
            Either(V("scalar"),V("vector")),Q("eq",units,G(driver,"/units",units)),Q("eq",G(driver,"/stateLaw",C(None)),C(None))),
            L([("region",At(V("regions"),C(0))),("native",G(records,"/native",records)),("landmarks",landmarks)],
                T(Both(Q("eq",G(V("native"),"/role"),role),Q("eq",G(V("native"),"/frame"),G(driver,"/frame"))),
                    T(V("scalar"),scalar,vector),C(None))),C(None)))
    correspondence=L([("observation",At(V("sources"),V("index"))),
        ("bindings",Map(G(V("observation"),"/observation/result/fields"),binding,"field"))],
        T(Both(Q("gt",Len(V("bindings")),C(0)),all_of(V("bindings"),Q("ne",V("item"),C(None)))),
            R(source=V("index"),bindings=V("bindings"),evidence=G(At(V("bindings"),C(0)),"/evidence")),C(None)))
    selected=Filter(C([{k:v for k,v in row.items() if k!="observedRenderPlanes"} for row in layouts]),
        Q("eq",G(V("item"),"/artworkSha256"),G(V("source"),"/sourceSha256")))
    return {"artwork.observed-original-layout":{"parameters":["source","sources"],"body":
        L([("matched",selected)],T(Q("eq",Len(V("matched")),C(1)),
            L([("layout",At(V("matched"),C(0))),("maps",Map(Range(C(0),Len(V("sources"))),correspondence,"index"))],
                T(all_of(V("maps"),Q("ne",V("item"),C(None))),
                    Merge(G(V("layout"),"/artwork"),R(correspondences=V("maps"),
                        sourceLayerObservation=G(V("layout"),"/sourceAuthority"),
                        originalArticulationEvidence=G(V("layout"),"/articulationPins"))),C(None))),C(None)))}}


def recomposition_inventory(layouts):
    return [{"schema":"asterion.e04-original-layer-recomposition/1","artworkSha256":row["artworkSha256"],
        "authoritySha256":row["sourceAuthority"]["mediaSha256"],
        "planes":[{key:plane[key] for key in ("region","layer","sourceSha256")} for plane in row["observedRenderPlanes"]]}
        for row in layouts if row["observedRenderPlanes"] and
            all("sourceSha256" in plane for plane in row["observedRenderPlanes"])]


def heldout_original_plane_crops(layouts,policy,budget):
    """Retainer-only capsule; never gives held-out material targets to the solver."""
    if policy.get("schema")!="asterion.native-revealed-material-continuity-policy/11":
        return []
    contacts={}
    for ray in policy["heldOutRayTraces"]:
        if ray["requireVerifiedStack"]:
            contacts.setdefault(ray["artworkSha256"],[]).append(ray)
    shared_limit=policy["maximumIsolatedBackingSamples"]
    used=sum(len(row["samples"]) for row in policy["isolatedBackings"])
    capsules=[];live=0
    try:
        for layout in layouts:
            plane_rows=layout["observedRenderPlanes"]
            rays=contacts.get(layout["artworkSha256"],())
            if not rays or not plane_rows or any("sourceSha256" not in p for p in plane_rows):
                continue
            by_key={(p["region"],p["layer"]):p for p in plane_rows}
            reviewed=[]
            for ray in rays:
                crops=[]
                for layer in ray["layers"]:
                    budget.charge(work=64)
                    target=by_key.get((layer["region"],layer["layer"]))
                    if target is None:
                        _fail("Held-out native ray lacks its exact independent observed layer original")
                    x,y=layer["materialCoordinate"];error=layer["maximumSourceCoordinateError"]
                    x0,y0,w,h=target["rect"]
                    left=max(x0,math.floor(x-error)-1);top=max(y0,math.floor(y-error)-1)
                    right=min(x0+w,math.ceil(x+error)+2);bottom=min(y0+h,math.ceil(y+error)+2)
                    crop={"region":target["region"],"layer":target["layer"],"sourceRect":target["rect"],
                        "sourceSha256":target["sourceSha256"],"sourceEvidence":target["originalEvidence"]}
                    if target.get("borrowVerifiedDisjointComposite"):
                        crop["borrowVerifiedDisjointComposite"]=True
                        budget.charge(reserve=2048)
                        live+=2048
                    else:
                        width=max(0,right-left);height=max(0,bottom-top)
                        span=width*height*4
                        used+=span
                        if used>shared_limit:
                            _fail("Original held-out material crops and registered backings exceed their combined signed sample bound")
                        reservation=span*4+2048
                        budget.charge(reserve=reservation,work=span*2)
                        live+=reservation
                        packed=target["rgbaHex"]
                        crop.update(availableRect=[left,top,width,height],
                            rgbaHex="".join(packed[((row-y0)*w+left-x0)*8:((row-y0)*w+right-x0)*8]
                                for row in range(top,bottom)) if width and height else "")
                    crops.append(crop)
                reviewed.append({"id":ray["id"],"planes":crops})
            capsules.append({"schema":"asterion.native-heldout-original-layer-crops/1","artworkSha256":layout["artworkSha256"],
                "sourceAuthority":layout["sourceAuthority"],"rays":reviewed})
        return capsules
    except BaseException:
        budget.release(live)
        raise


def original_plane_terms(layouts, define, call):
    """Compile bounded exact plate reads for the calibrated material ray path."""
    from ..knowledge_providers import A, At, Both, C, Filter, G, L, Len, List, Map, Merge, Q, R, T, V, Z

    tiles=[];catalog=[]
    for layout in layouts:
        rows=[]
        for plane in layout["observedRenderPlanes"]:
            meta={k:v for k,v in plane.items() if k not in ("rgbaHex","inverseCompositing","originalEvidence")}
            if "inverseCompositing" in plane:
                proof=plane["inverseCompositing"]
                meta["inverseCalibration"]={"fitComposites":[row["composite"]["mediaSha256"] for row in proof["fitEvidence"]],
                    "heldOutComposite":proof["heldOutEvidence"]["composite"]["mediaSha256"],"observedOriginalPixels":False,
                    "knownMaterialTexels":proof["knownMaterialTexels"],"unknownMaterialTexels":proof["unknownMaterialTexels"]}
            meta["slot"]=len(tiles)
            rows.append(meta);tiles.append(plane)
        if rows:
            catalog.append({"artwork":layout["artworkSha256"],"authority":layout["sourceAuthority"]["mediaSha256"],"planes":rows})
    if not tiles:
        return False

    def all_of(source,predicate,name="item"):
        return Q("eq",Len(Filter(source,predicate,name)),Len(source))

    # Select the actual matching authorized composition once per window.
    # No protected package has to send all raw background planes on each
    # frame: the program stores only exact packed per-source run blocks.
    matches=Filter(C(catalog),Both(Q("eq",G(V("item"),"/artwork"),G(V("source"),"/sourceSha256")),
        Q("eq",G(V("item"),"/authority"),G(V("artwork"),"/sourceLayerObservation/mediaSha256",C(None)))))
    same=lambda first,second:Both(Q("eq",G(first,"/region"),G(second,"/region")),
                                 Q("eq",G(first,"/layer"),G(second,"/layer")))
    admitted=L([("selected",matches)],
        T(Q("eq",Len(V("selected")),C(1)),G(At(V("selected"),C(0)),"/planes"),C([])))
    complete=Both(Q("gt",Len(V("planes")),C(0)),
        all_of(V("originalCells"),Q("eq",Len(Filter(V("planes"),same(V("cell"),V("plane")),"plane")),C(1)),"cell"))
    define("admit-original-render-planes",["source","artwork","originalCells"],
        L([("planes",admitted),("complete",complete)],Merge(V("source"),R(observedOriginalRenderPlanes=V("planes"),
            completeObservedLayerFootprintDomain=V("complete"),
            completeLayerMaterialDomain=Both(V("complete"),all_of(V("planes"),Q("eq",G(V("item"),"/partialMaterial",C(False)),C(False)))),
            completeObservedOriginalLayerDomain=Both(V("complete"),
                all_of(V("planes"),Q("ne",G(V("item"),"/sourceSha256",C(None)),C(None))))))))

    def x_block(tile,y,left,right):
        x0,_,w,_=tile["rect"]
        if right-left<=24:
            at=(y*w+left)*8
            return At(C([int(tile["rgbaHex"][p:p+8],16) for p in range(at,at+(right-left)*8,8)]),Z("sub",V("x"),C(x0+left)))
        pivot=left+(right-left)//2
        return T(Q("lt",V("x"),C(x0+pivot)),x_block(tile,y,left,pivot),x_block(tile,y,pivot,right))

    def y_block(tile,first,last):
        _,y0,w,_=tile["rect"]
        if last-first==1:
            return x_block(tile,first,0,w)
        pivot=first+(last-first)//2
        return T(Q("lt",V("y"),C(y0+pivot)),y_block(tile,first,pivot),y_block(tile,pivot,last))

    def plane_block(first,last):
        if last-first==1:
            tile=tiles[first]
            if tile.get("borrowVerifiedDisjointComposite"):
                return C(0)  # This compact branch has no packed payload.
            return y_block(tile,0,tile["rect"][3])
        pivot=first+(last-first)//2
        return T(Q("lt",V("slot"),C(pivot)),plane_block(first,pivot),plane_block(pivot,last))

    rect=G(V("plane"),"/rect")
    in_rect=Both(Q("ge",V("x"),At(rect,C(0))),Q("lt",V("x"),Z("add",At(rect,C(0)),At(rect,C(2)))),
                 Q("ge",V("y"),At(rect,C(1))),Q("lt",V("y"),Z("add",At(rect,C(1)),At(rect,C(3)))))
    at_source=T(call("isolated-source-tap",R(point=List(V("x"),V("y"))),V("originalCells"),
            G(V("plane"),"/region"),G(V("plane"),"/layer")),
        Map(C([0,1,2,3]),call("pixel",G(V("source"),"/pixels"),V("item"),V("x"),V("y"))),C([-1.,-1.,-1.,-1.]))
    from .animation_inverse_alpha import UNKNOWN_MATERIAL
    missing=int.from_bytes(bytes(UNKNOWN_MATERIAL),"big")
    packed=L([("slot",G(V("plane"),"/slot")),("packed",plane_block(0,len(tiles)))],
        T(Both(G(V("plane"),"/partialMaterial",C(False)),Q("eq",V("packed"),C(missing))),C(None),
            Map(C([16777216,65536,256,1]),A("sub",A("div",Z("rem",Z("div",V("packed"),V("item")),C(256)),C(127.5)),C(1.)))))
    define("observed-original-plane-texel",["plane","source","originalCells","x","y"],
        T(in_rect,T(G(V("plane"),"/borrowVerifiedDisjointComposite",C(False)),at_source,packed),C([-1.,-1.,-1.,-1.])))

    px,py=At(V("position"),C(0)),At(V("position"),C(1))
    # Support both edge texels and positive sub-pixel weights outside the
    # retained crop. Its fully read original proves zero alpha outside.
    support=Both(Q("gt",px,A("sub",At(rect,C(0)),C(1.))),
        Q("lt",px,Z("add",At(rect,C(0)),At(rect,C(2)))),
        Q("gt",py,A("sub",At(rect,C(1)),C(1.))),
        Q("lt",py,Z("add",At(rect,C(1)),At(rect,C(3)))))
    dx,dy=At(V("corner"),C(0)),At(V("corner"),C(1))
    wx=T(Q("eq",dx,C(0)),A("sub",C(1.),V("fx")),V("fx"))
    wy=T(Q("eq",dy,C(0)),A("sub",C(1.),V("fy")),V("fy"))
    rows=Filter(Map(C([[0,0],[1,0],[0,1],[1,1]]),
        R(x=Z("add",V("x"),dx),y=Z("add",V("y"),dy),weight=A("mul",wx,wy),
            contributes=Both(Q("gt",wx,C(0.)),Q("gt",wy,C(0.)))),"corner"),G(V("item"),"/contributes"))
    tap_rgba=call("observed-original-plane-texel",V("plane"),V("source"),V("originalCells"),
        G(V("item"),"/x"),G(V("item"),"/y"))
    tap_weight=A("mul",G(V("item"),"/weight"),A("div",A("add",At(V("rgba"),C(3)),C(1.)),C(2.)))
    samples=Map(V("rows"),L([("rgba",tap_rgba)],T(Q("eq",V("rgba"),C(None)),C(None),
        R(values=V("rgba"),weight=tap_weight))))
    from .artwork_motion_native import _integer, _sum
    measure=lambda term:_sum(Map(V("samples"),term))
    channel_weight=A("mul",G(V("item"),"/weight"),At(G(V("item"),"/values"),V("channel")))
    rgb=Map(C([0,1,2]),T(Q("gt",V("alpha"),C(0.)),
        A("div",measure(channel_weight),V("alpha")),C(-1.)),"channel")
    from ..knowledge_providers import Concat
    filtered=L([("x",_integer(A("floor",px))),("y",_integer(A("floor",py))),
        ("fx",A("sub",px,V("x"))),("fy",A("sub",py,V("y"))),("rows",rows),("samples",samples)],
        T(all_of(V("samples"),Q("ne",V("item"),C(None))),L([("alpha",measure(G(V("item"),"/weight")))],
            R(values=Concat(rgb,List(A("sub",A("mul",C(2.),V("alpha")),C(1.)))),
                definitelyOpaque=all_of(V("samples"),Q("ge",At(G(V("item"),"/values"),C(3)),C(1.))),
                hasInk=Q("gt",Len(Filter(V("samples"),Q("gt",At(G(V("item"),"/values"),C(3)),C(-1.)))),C(0)))),C(None)))
    empty=R(values=C([-1.,-1.,-1.,-1.]),definitelyOpaque=C(False),hasInk=C(False))
    matching=Filter(G(V("source"),"/observedOriginalRenderPlanes",C([])),Both(
        Q("eq",G(V("item"),"/region"),V("region")),Q("eq",G(V("item"),"/layer"),V("layer"))))
    sampled=L([("sample",T(support,filtered,empty))],T(Q("eq",V("sample"),C(None)),C(None),
        Merge(V("sample"),R(sourceSha256=G(V("plane"),"/sourceSha256",C(None)),
            derivedSha256=G(V("plane"),"/derivedSha256",C(None)),inverseCalibration=G(V("plane"),"/inverseCalibration",C(None))))))
    define("read-observed-original-plane",["source","originalCells","region","layer","position"],L([("matches",matching)],
        T(Q("eq",Len(V("matches")),C(1)),L([("plane",At(V("matches"),C(0)))],sampled),C(None))))
    return True

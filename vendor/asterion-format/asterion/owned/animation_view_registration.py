"""Bounded original-to-original discovery for E04 material-view registration.

Measure features on observed image content. Match reciprocally, fit only a
designated spatial partition, validate the resulting geometry against
reserved features, and never extend it beyond the supported hull.
"""
from __future__ import annotations

from fractions import Fraction
import math
from random import Random

from .contracts import OwnedFault


def _fail(detail):
    raise OwnedFault("unresolved_material_view_registration",detail)


_POLICY={"geometry","maximumFeatures","maximumHypotheses","maximumDescriptorDistance","descriptorRatio",
         "maximumPixelResidual","minimumFitInliers","minimumCheckInliers","minimumHullFraction"}


def validate_discovery(policy):
    fields=_POLICY|{"radiometry"} if isinstance(policy,dict) and "radiometry" in policy else _POLICY
    if (not isinstance(policy,dict) or set(policy)!=fields or policy["geometry"] not in ("affine","projective")
            or type(policy["maximumFeatures"]) is not int or not 16<=policy["maximumFeatures"]<=128
            or type(policy["maximumHypotheses"]) is not int or not 8<=policy["maximumHypotheses"]<=256
            or type(policy["minimumFitInliers"]) is not int or not 5<=policy["minimumFitInliers"]<policy["maximumFeatures"]
            or type(policy["minimumCheckInliers"]) is not int or not 3<=policy["minimumCheckInliers"]<=32
            or policy["minimumFitInliers"]+policy["minimumCheckInliers"]>policy["maximumFeatures"]
            or any(type(policy[k]) not in (int,float) or not 0<policy[k]<=high for k,high in (
                 ("maximumDescriptorDistance",1.),("descriptorRatio",0.9),("maximumPixelResidual",2.),
                 ("minimumHullFraction",1.)))):
        _fail("Automatic view registration needs signed population, residual, ambiguity and coverage bounds")
    if "radiometry" in policy:
        from .animation_view_radiometry import validate_radiometry
        validate_radiometry(policy["radiometry"])
    return policy


def _features(pixels,rect,maximum,budget,visibility=None):
    import numpy as np
    x0,y0,w,h=rect
    if min(w,h)<20 or x0+w>pixels.shape[1] or y0+h>pixels.shape[0]:
        _fail("Measured feature crop is too small or leaves its actual source")
    reservation=w*h*176+maximum*1536
    budget.charge(work=64*w*h,reserve=reservation)
    try:
        # Keep detector state in the actual isolated capture coordinate space.
        raw=pixels[y0:y0+h,x0:x0+w]
        opacity=raw[:,:,3].astype(np.float64)/255.
        if visibility is not None:
            measured=np.frombuffer(visibility,dtype=np.uint8).reshape((h,w))
            opacity*=measured
        light=(raw[:,:,0]*0.2126+raw[:,:,1]*0.7152+raw[:,:,2]*0.0722)*opacity
        gx=(light[1:-1,2:]-light[1:-1,:-2])*0.5
        gy=(light[2:,1:-1]-light[:-2,1:-1])*0.5
        xy=gx*gy
        xx=gx*gx; yy=gy*gy
        def neighbourhood(field):
            return sum(field[dy:dy+h-4,dx:dx+w-4] for dy in range(3) for dx in range(3))
        xx,yy,xy=neighbourhood(xx),neighbourhood(yy),neighbourhood(xy)
        # Exact deterministic ranking by sum-of-gradient covariance corner
        # strength with an alpha guard at every descriptor tap.
        score=xx*yy-xy*xy-0.045*(xx+yy)**2
        margin=10
        columns=max(1,min(maximum,int(math.sqrt(maximum*w/h))))
        lines=max(1,maximum//columns)
        points=[]; descriptors=[]
        centre_grid=tuple((px/2.,py/2.) for py in (-2,-1,0,1,2) for px in (-2,-1,0,1,2))

        def texel(px,py):
            ix,iy=math.floor(px),math.floor(py)
            dx,dy=px-ix,py-iy
            if ix<0 or iy<0 or ix+1>=w or iy+1>=h:
                return None
            if opacity[iy:iy+2,ix:ix+2].min()<0.5:
                return None
            return float((1.-dy)*((1.-dx)*light[iy,ix]+dx*light[iy,ix+1])+
                              dy*((1.-dx)*light[iy+1,ix]+dx*light[iy+1,ix+1]))

        for row in range(lines):
            first_y=margin+(h-2*margin)*row//lines
            last_y=margin+(h-2*margin)*(row+1)//lines
            for col in range(columns):
                first_x=margin+(w-2*margin)*col//columns
                last_x=margin+(w-2*margin)*(col+1)//columns
                if first_y==last_y or first_x==last_x:
                    continue
                view=score[first_y-2:last_y-2,first_x-2:last_x-2]
                # Try a few locally strongest observations so an alpha edge
                # does not suppress other observed structure in the cell.
                top=min(4,view.size)
                population=np.argpartition(view,view.size-top,axis=None)[-top:]
                order=sorted((int(i) for i in population),key=lambda i:(-float(view.flat[i]),i))
                for i in order:
                    if view.flat[i]<=1.0:
                        continue
                    py=first_y+i//view.shape[1]; px=first_x+i%view.shape[1]
                    if opacity[py-3:py+4,px-3:px+4].min()<0.5:
                        continue
                    xg,yg=px-1,py-1
                    local_x=gx[yg-2:yg+3,xg-2:xg+3]
                    local_y=gy[yg-2:yg+3,xg-2:xg+3]
                    vx=float(local_x.sum());vy=float(local_y.sum())
                    angle=math.atan2(vy,vx) if (vx or vy) else 0.
                    family=[]
                    budget.charge(work=2400)
                    for radius in (3.,5.,6.):
                        # Complementary directions cope with reversal of the
                        # dominant gradient on a locally symmetric feature.
                        for direction in (angle,angle+math.pi):
                            c,s=math.cos(direction)*radius,math.sin(direction)*radius
                            patch=[texel(px+c*j-s*k,py+s*j+c*k) for j,k in centre_grid]
                            if any(value is None for value in patch):
                                family.append(None)
                                continue
                            patch=np.asarray(patch,dtype=np.float64)
                            patch-=patch.mean()
                            length=float(np.linalg.norm(patch))
                            family.append(patch/length if length>4. else None)
                    if sum(value is not None for value in family)>=2:
                        points.append((px+x0,py+y0))
                        descriptors.append(family)
                        break
        if not points:
            _fail("Observed material has no distinctive, fully supported image features")
        # Reserve only returned descriptor rows after temporary detector image
        # values are released. Arrays are bounded by admitted feature count.
        kept=len(points)*1536
        budget.charge(reserve=kept)
        return points,descriptors,kept
    finally:
        budget.release(reservation)


def _matches(target,capture,policy,budget):
    import numpy as np
    ap,ad,_=target; bp,bd,_=capture
    na,nb=len(ap),len(bp)
    if min(na,nb)<policy["minimumFitInliers"]+policy["minimumCheckInliers"]:
        _fail("Not enough distinctive observed features in both views")
    memory=na*nb*40+(na+nb)*25*32
    budget.charge(reserve=memory,work=na*nb*6*6*52)
    try:
        distances=np.full((na,nb),np.inf)
        for i in range(6):
            aa=np.asarray([r[i] if r[i] is not None else np.zeros(25) for r in ad])
            has_a=np.asarray([r[i] is not None for r in ad])
            for j in range(6):
                budget.charge(work=1)
                bb=np.asarray([r[j] if r[j] is not None else np.zeros(25) for r in bd])
                has_b=np.asarray([r[j] is not None for r in bd])
                compared=np.maximum(0.,2.-2.*(aa@bb.T))
                np.minimum(distances,np.where(has_a[:,None]&has_b[None,:],compared,np.inf),out=distances)
        ratio=policy["descriptorRatio"]**2
        a_best=np.argsort(distances,axis=1,kind="stable")
        b_best=np.argsort(distances,axis=0,kind="stable")
        matches=[]
        for i,row in enumerate(a_best):
            j,other=int(row[0]),int(row[1])
            best=float(distances[i,j]); opponent=float(distances[i,other])
            reverse=int(b_best[0,j]); ambiguity=float(distances[b_best[1,j],j])
            if (reverse==i and math.isfinite(opponent) and math.isfinite(ambiguity)
                    and best<=policy["maximumDescriptorDistance"] and best<ratio*min(opponent,ambiguity)):
                matches.append((ap[i],bp[j],best))
        return sorted(matches,key=lambda r:(r[0][1],r[0][0],r[1]))
    finally:
        budget.release(memory)


def _normalize(points):
    import numpy as np
    points=np.asarray(points,dtype=np.float64)
    centre=points.mean(axis=0)
    span=float(np.sqrt(((points-centre)**2).sum()/len(points)))
    if span<=1.e-5:
        return None,None
    k=math.sqrt(2.)/span
    return (points-centre)*k,np.array([[k,0.,-k*centre[0]],[0.,k,-k*centre[1]],[0.,0.,1.]])


def _fit(pairs,affine,budget):
    import numpy as np
    budget.charge(work=len(pairs)*1536)
    points,source=_normalize([row[0] for row in pairs])
    observed,destination=_normalize([row[1] for row in pairs])
    if points is None or observed is None:
        return None
    system=[]; observations=[]
    for (x,y),(u,v) in zip(points,observed,strict=True):
        system.extend(((x,y,1.,0.,0.,0.),(0.,0.,0.,x,y,1.)) if affine else
            ((x,y,1.,0.,0.,0.,-u*x,-u*y),(0.,0.,0.,x,y,1.,-v*x,-v*y)))
        observations.extend((u,v))
    try:
        parameters,_,rank,spectrum=np.linalg.lstsq(system,observations,rcond=1.e-9)
        if rank!=(6 if affine else 8) or spectrum[-1]<spectrum[0]*1.e-6:
            return None
        a,b,u,c,d,v=parameters[:6]
        bottom=(0.,0.,1.) if affine else (*parameters[6:],1.)
        matrix=np.linalg.solve(destination,np.array([[a,b,u],[c,d,v],bottom]))@source
    except np.linalg.LinAlgError:
        return None
    if not np.isfinite(matrix).all() or abs(float(np.linalg.det(matrix)))<=1.e-12:
        return None
    return matrix


def _map(matrix,p):
    a,b,c=matrix
    x,y=p
    d=c[0]*x+c[1]*y+c[2]
    if not math.isfinite(d) or abs(d)<=1.e-12:
        return None
    u=(a[0]*x+a[1]*y+a[2])/d
    v=(b[0]*x+b[1]*y+b[2])/d
    return (u,v) if math.isfinite(u) and math.isfinite(v) else None


def _residual(matrix,pair):
    target=_map(matrix,pair[0])
    return math.dist(target,pair[1]) if target is not None else math.inf


def _hull(points):
    points=sorted(set(points))
    def cross(a,b,c):
        return (b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0])
    def chain(rows):
        result=[]
        for point in rows:
            while len(result)>=2 and cross(result[-2],result[-1],point)<=0:
                result.pop()
            result.append(point)
        return result[:-1]
    result=chain(points)+chain(reversed(points))
    area=abs(sum(a[0]*b[1]-a[1]*b[0] for a,b in zip(result,result[1:]+result[:1],strict=True)))*0.5
    return result,area


def auto_register_views(reference,reference_rect,capture,capture_rect,source_rect,policy,budget,*,visibility=None):
    import numpy as np
    maximum=policy["maximumFeatures"]
    first=_features(reference,reference_rect,maximum,budget,visibility)
    second=None
    scratch=0
    try:
        second=_features(capture,capture_rect,maximum,budget)
        rx,ry,_,_=reference_rect
        sx,sy,sw,sh=source_rect
        matches=[((a[0]+sx-rx,a[1]+sy-ry),b,score) for a,b,score in _matches(first,second,policy,budget)]
        # Freeze the held-out spatial groups before checking any hypothesis.
        fit=[pair for i,pair in enumerate(matches) if i%4!=0]
        check=[pair for i,pair in enumerate(matches) if i%4==0]
        if len(fit)<policy["minimumFitInliers"] or len(check)<policy["minimumCheckInliers"]:
            _fail("Reciprocal correspondences do not supply both fit and reserved spatial observations")
        required_scratch=maximum*(4096+16*policy["maximumHypotheses"])
        budget.charge(reserve=required_scratch)
        scratch=required_scratch
        minimum=policy["minimumFitInliers"]
        cap=policy["maximumPixelResidual"]
        affine=policy["geometry"]=="affine"
        joint=3 if affine else 4
        rng=Random((len(fit)<<16)+len(check))
        ordered=sorted(fit,key=lambda pair:pair[2])
        attempted=set(); candidates=[]
        # Bounded deterministic robust search over observed match locations.
        for i in range(policy["maximumHypotheses"]):
            indices=tuple(range(joint)) if i==0 else tuple(sorted(rng.sample(range(len(fit)),joint)))
            if indices in attempted:
                budget.charge(work=1)
                continue
            attempted.add(indices)
            h=_fit([ordered[j] for j in indices],affine,budget)
            if h is None:
                continue
            budget.charge(work=len(fit)*40)
            residuals=[_residual(h,r) for r in fit]
            inside=tuple(i for i,error in enumerate(residuals) if error<=cap)
            if len(inside)>=minimum:
                candidates.append((-len(inside),sum(residuals[i]**2 for i in inside)/len(inside),inside))
        if not candidates:
            _fail("No uniquely supported geometric motion connects the two observed material views")
        candidates.sort()
        best=candidates[0]
        basis=[fit[i] for i in best[2]]
        final=_fit(basis,affine,budget)
        if final is None:
            _fail("Observed material view fit lost numerical rank")
        probes=[(sx,sy),(sx+sw-1,sy),(sx,sy+sh-1),(sx+sw-1,sy+sh-1)]
        for contender in candidates[:8]:
            if contender[0]!=best[0] or contender[1]>best[1]+(cap/2.)**2 or contender[2]==best[2]:
                continue
            alternate=_fit([fit[i] for i in contender[2]],affine,budget)
            if alternate is not None and any(p is None or q is None or math.dist(p,q)>2.*cap
                for p,q in ((_map(final,probe),_map(alternate,probe)) for probe in probes)):
                _fail("Independent view features support incompatible registrations")
        reliable_fit=[pair for pair in basis if _residual(final,pair)<=cap]
        reliable_check=[pair for pair in check if _residual(final,pair)<=cap]
        if len(reliable_fit)<minimum or len(reliable_check)<policy["minimumCheckInliers"]:
            _fail("Recovered view geometry did not generalize to reserved spatial features")
        centre=sx+(sw-1)*0.5,sy+(sh-1)*0.5
        den=float(final[2,0]*centre[0]+final[2,1]*centre[1]+final[2,2])
        if abs(den)<1.e-10:
            _fail("Recovered perspective is singular near the observed material")
        normalized=final/den
        coeffs=np.rint(normalized*(1<<22))
        if not np.isfinite(coeffs).all() or (np.abs(coeffs)>=2**52).any():
            _fail("Recovered geometric coefficients exceed exact replay precision")
        matrix=[[int(value) for value in row] for row in coeffs]
        a,b,c=matrix
        if sum(a[i]*(b[(i+1)%3]*c[(i+2)%3]-b[(i+2)%3]*c[(i+1)%3]) for i in range(3))==0:
            _fail("Portable fitted view map lost independent material dimensions")
        if any(c[0]*x+c[1]*y+c[2]<1<<15 for x,y in probes):
            _fail("Recovered geometric map crosses a pole on the material chart")
        # Re-evaluate the serialized transform, not the floating-point fit.
        for group,required in ((reliable_fit,minimum),(reliable_check,policy["minimumCheckInliers"])):
            group[:]=[pair for pair in group if _residual(matrix,pair)<=cap]
            if len(group)<required:
                _fail("Portable projective coefficients no longer agree with measured features")
        hull,area=_hull([row[0] for row in reliable_fit+reliable_check])
        if len(hull)<3 or area<policy["minimumHullFraction"]*(sw-1)*(sh-1):
            _fail("Measured matches cover too little of the requested material chart")
        edges=[(a[1]-b[1],b[0]-a[0],a[0]*b[1]-b[0]*a[1])
               for a,b in zip(hull,hull[1:]+hull[:1],strict=True)]
        def supported(x,y):
            return all(a*x+b*y+c>=0 for a,b,c in edges)
        def sample(point):
            x,y=point
            if not supported(x,y):
                return None
            d=c[0]*x+c[1]*y+c[2]
            return Fraction(a[0]*x+a[1]*y+a[2],d),Fraction(b[0]*x+b[1]*y+b[2],d)
        return sample,{"matrix":[a[:2],b[:2]],"offset":[a[2],b[2]],"denominator":c,
            "captureBounds":capture_rect,"fitInliers":len(reliable_fit),"reservedInliers":len(reliable_check),
            "maximumReservedResidual":max(_residual(matrix,p) for p in reliable_check),
            "supportedHull":[list(p) for p in hull],"method":"reciprocal-gradient-patches-and-reserved-spatial-projective-fit"}
    finally:
        budget.release(first[2]+(second[2] if second is not None else 0)+scratch)

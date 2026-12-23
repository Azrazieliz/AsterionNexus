"""Developmental numerical reference for the owned native view acquisition.

This consumes actual decoded image tensors and the independently constructed
editable asset. Acquisition is callable source only; importing this module
does not retrieve evidence, create examples, initialize models or train them.
"""
from __future__ import annotations

from copy import deepcopy
import math
import random
from .contracts import OwnedFault,canonical,digest
from .resolver import object_schema
from .geometry_reference_native import reference_policy


def proposal_schema(asset,views,policy):
    bounded={"type":"number","minimum":0,"maximum":1,"maxDigits":20}
    label={"type":"string","minLength":1,"maxLength":policy["maximum_label_bytes"]}
    endpoints=[]
    for component in asset["components"]:
        endpoints.append(object_schema({"component":{"enum":[component["id"]]},
            "vertex":{"type":"integer","minimum":0,"maximum":len(component["vertices"])-1,"maxDigits":20},
            "visibility":{"enum":["visible","occluded","outside","unsupported"]},"feature":{"enum":["edge","corner","alpha-boundary"]},
            "image":{"type":"array","items":bounded,"minItems":2,"maxItems":2},
            "sigma":{"type":"array","items":{**bounded,"minimum":1e-12},"minItems":2,"maxItems":2},"confidence":bounded,"reason":label}))
    view=object_schema({"view":{"type":"integer","minimum":0,"maximum":views-1,"maxDigits":20},
        "model":{"enum":["perspective","affine"]},"anchors":{"type":"array","minItems":0,"maxItems":policy["maximum_anchors"],"items":{"oneOf":endpoints}}})
    return object_schema({"views":{"type":"array","minItems":views,"maxItems":views,"items":view}})


def measure(view,anchor,policy,budget):
    raw=view["pixels"];_,channels,height,width=raw["shape"];values=raw["values"];alpha=anchor["feature"]=="alpha-boundary"
    if raw["shape"][0]!=1 or channels not in (3,4) or len(values)!=channels*height*width:
        raise OwnedFault("invalid_observation","Reference support requires actual complete NCHW image pixels")
    confidence=policy["calibration"]["confidence"];p=min(1-1e-12,max(1e-12,anchor["confidence"]))
    p=1/(1+math.exp(-max(-700,min(700,(math.log(p/(1-p))+confidence["offset"])/confidence["temperature"]))))
    if anchor["visibility"]!="visible" or p<policy["minimum_confidence"] or alpha and channels!=4:
        return {"state":anchor["visibility"] if anchor["visibility"]!="visible" else "uncertain" if p<policy["minimum_confidence"] else "unsupported",
            "reason":"visibility-or-calibrated-confidence-does-not-support-measurement"}
    center=[anchor["image"][0]*width-.5,anchor["image"][1]*height-.5];r=policy["patch_radius"]
    left,right=max(1,math.floor(center[0])-r),min(width-1,math.floor(center[0])+r+2)
    top,bottom=max(1,math.floor(center[1])-r),min(height-1,math.floor(center[1])+r+2)
    if right<=left or bottom<=top:return {"state":"unsupported","reason":"no-interior-image-support"}
    def intensity(x,y):
        offset=y*width+x;plane=width*height
        return float(values[3*plane+offset] if alpha else values[offset]*.2126+values[plane+offset]*.7152+values[2*plane+offset]*.0722)
    memory=(right-left)*(bottom-top)*256+8192;budget.charge(reserve=memory)
    try:
        rows=[];xx=yy=xy=energy=0.
        for y in range(top,bottom):
            for x in range(left,right):
                budget.charge(work=64)
                gx=(intensity(x+1,y)-intensity(x-1,y))*.5;gy=(intensity(x,y+1)-intensity(x,y-1))*.5
                weight=gx*gx+gy*gy;rows.append((x,y,weight));xx+=gx*gx;yy+=gy*gy;xy+=gx*gy;energy+=weight
        strength=(energy-math.sqrt((xx-yy)**2+4*xy*xy))*.5 if anchor["feature"]=="corner" else energy
        if strength<policy["minimum_patch_energy"]:return {"state":"unsupported","reason":"insufficient-actual-image-signal"}
        center=[math.fsum(row[axis]*row[2] for row in rows)/energy for axis in (0,1)]
        variance=[math.fsum((row[axis]-center[axis])**2*row[2] for row in rows)/energy for axis in (0,1)]
        if math.sqrt(sum(variance))>policy["maximum_patch_spread"]:return {"state":"uncertain","reason":"image-support-is-not-localized"}
        original=view["reference"]["native"];scale=[original["width"]/width,original["height"]/height]
        return {"state":"measured-image-support","image":[(center[axis]+.5)*scale[axis]-.5 for axis in (0,1)],
            "sigma":[max(policy["sigma_floor_pixels"],scale[axis]*math.sqrt(variance[axis]+(anchor["sigma"][axis]*[width,height][axis])**2)) for axis in (0,1)],
            "signalEnergy":energy,"featureStrength":strength,"correspondenceProbability":p,"pixelWindow":[left,top,right,bottom],
            "source":view["reference"],"semanticCorrespondence":"owned-inferred","canonicalFact":False}
    finally:budget.release(memory)


def fit_camera(fitting,heldout,model,policy,budget):
    import numpy as np
    def missing(reason):return {"state":"unresolved","reason":reason,"calibrationEstablished":False}
    if len(fitting)<policy["minimumFitAnchors"] or len(heldout)<policy["minimumHeldoutAnchors"]:
        return missing("insufficient-independent-camera-anchor-support")
    count=len(fitting)+len(heldout);memory=count*4096+(64<<10);budget.charge(reserve=memory)
    try:
        points=np.asarray([row["point"] for row in fitting],dtype=np.float64);images=np.asarray([row["image"] for row in fitting],dtype=np.float64)
        sigma=np.asarray([row["sigma"] for row in fitting],dtype=np.float64)
        if not np.isfinite(points).all() or not np.isfinite(images).all() or not np.isfinite(sigma).all() or np.any(sigma<=0):
            raise OwnedFault("invalid_observation","Camera pairs require finite actual points and positive uncertainty")
        center=points[0]+np.mean(points-points[0],axis=0);scale=np.max(np.abs(points-center))
        if scale<=0 or not math.isfinite(scale):return missing("degenerate-camera-coordinate-support")
        normalized=(points-center)/scale;design=np.column_stack((normalized,np.ones(len(points))))
        if model=="affine":
            matrix=np.zeros((3,4));matrix[2,3]=1
            for axis in (0,1):
                weights=(sigma[:,axis].min()/sigma[:,axis])**2;weights/=weights.sum()
                mean=np.sum(normalized*weights[:,None],axis=0);target=np.sum(images[:,axis]*weights)
                deviations=normalized-mean;covariance=(deviations*weights[:,None]).T@deviations
                budget.charge(work=len(points)*160+128)
                if np.linalg.det(covariance)<policy["affine"]["minimum_covariance_determinant"]:return missing("rank-deficient-affine-camera")
                slopes=np.linalg.solve(covariance,deviations.T@(weights*(images[:,axis]-target)))
                matrix[axis,:3]=slopes/scale;matrix[axis,3]=target-slopes@mean-matrix[axis,:3]@center
            axes=matrix[:2,:3];separation=np.linalg.norm(np.cross(axes[0]/np.linalg.norm(axes[0]),axes[1]/np.linalg.norm(axes[1])))
            if not np.isfinite(separation) or separation<policy["affine"]["minimum_axis_separation"]:return missing("parallel-camera-axes")
            iterations=1
        elif model=="perspective":
            image_center=images[0]+np.mean(images-images[0],axis=0);image_scale=np.max(np.abs(images-image_center))
            if image_scale<=0 or not math.isfinite(image_scale):return missing("degenerate-camera-coordinate-support")
            image=(images-image_center)/image_scale;weights=np.ones_like(sigma)
            for _ in range(policy["iterations"]):
                budget.charge(work=len(points)*1000+policy["eigenSweeps"]*13000)
                normal=np.zeros((12,12))
                for index,point in enumerate(design):
                    for axis in (0,1):
                        row=np.zeros(12);row[axis*4:axis*4+4]=point;row[8:]=-image[index,axis]*point
                        normal+=weights[index,axis]*(sigma.min()/sigma[index,axis])**2*np.outer(row,row)
                eigen,vectors=np.linalg.eigh(normal)
                if eigen[-1]<=0 or eigen[0]<-policy["rankTolerance"]*eigen[-1] or eigen[1]<=policy["rankTolerance"]*eigen[-1]:
                    return missing("rank-deficient-or-unresolved-projective-camera")
                local=vectors[:,0].reshape(3,4)
                image_transform=np.array([[image_scale,0,image_center[0]],[0,image_scale,image_center[1]],[0,0,1.]])
                world_transform=np.eye(4);world_transform[:3,:3]/=scale;world_transform[:3,3]=-center/scale
                matrix=image_transform@local@world_transform;projected=points@matrix[:,:3].T+matrix[:,3]
                gauge=sorted(projected[:,2])[len(points)//2]
                if gauge==0 or not math.isfinite(gauge):return missing("unobservable-camera-depth-gauge")
                matrix/=gauge;projected/=gauge
                if not np.isfinite(projected).all() or np.any(projected[:,2]<=policy["minimumDepth"]):return missing("camera-cheirality-conflict")
                residual=np.abs((projected[:,:2]/projected[:,2,None]-images)/sigma)
                weights=np.minimum(1,policy["huberSigma"]/np.maximum(residual,policy["huberSigma"]))/projected[:,2,None]**2
            iterations=policy["iterations"]
        else:raise OwnedFault("invalid_camera","An actual affine or projective camera hypothesis is required")
        def residual(rows):
            result=[];squared=0
            for row in rows:
                budget.charge(work=48);p=matrix@np.array([*row["point"],1.])
                if not np.isfinite(p).all() or p[2]<=policy["minimumDepth"]:return None
                predicted=p[:2]/p[2];errors=(predicted-row["image"])/row["sigma"];square=float(errors@errors);squared+=square
                result.append({"predicted":predicted.tolist(),"normalizedErrors":errors.tolist(),"squaredError":square})
            return math.sqrt(squared/(2*len(rows))),result
        fitting_result,heldout_result=residual(fitting),residual(heldout)
        if fitting_result is None or heldout_result is None:return missing("invalid-camera-independent-projection")
        fit_rms,fit_rows=fitting_result;held_rms,held_rows=heldout_result
        if fit_rms>policy["maximumFitRmsSigma"] or held_rms>policy["maximumHeldoutRmsSigma"]:
            return {**missing("independent-camera-reprojection-outside-policy"),"fitRmsSigma":fit_rms,"heldoutRmsSigma":held_rms}
        return {"state":"fitted","model":model,"matrix":matrix.tolist(),"fitRmsSigma":fit_rms,"heldoutRmsSigma":held_rms,"fit":fit_rows,"heldout":held_rows,
            "iterations":iterations,"physicalIntrinsicsEstablished":False,"worldScaleEstablished":False,"calibrationEstablished":False,
            "numericPolicy":"development-normalized-weighted-projective-pairs/v1","canonicalWrite":False}
    finally:budget.release(memory)


def acquire(asset,views,proposal,overrides,policy,budget):
    policy=reference_policy(policy);components={row["id"]:row for row in asset["components"]};rows=proposal["views"]
    if len(rows)!=len(views) or {row["view"] for row in rows}!=set(range(len(views))) or overrides and len(overrides)!=len(views):
        raise OwnedFault("invalid_native_scope","Complete acquired camera views must name actual selected originals")
    acquired=[]
    for proposal in sorted(rows,key=lambda row:row["view"]):
        view=views[proposal["view"]];measurements=[];used=set()
        for anchor in proposal["anchors"]:
            budget.charge(work=1);key=(anchor["component"],anchor["vertex"])
            if key in used or key[0] not in components or type(key[1]) is not int or not 0<=key[1]<len(components[key[0]]["vertices"]):
                raise OwnedFault("invalid_native_scope","Correspondence names a duplicate or unavailable actual vertex")
            used.add(key)
            measurements.append({**measure(view,anchor,policy,budget),"component":key[0],"vertex":key[1],"point":components[key[0]]["vertices"][key[1]],"proposal":anchor})
        observed=sorted((row for row in measurements if row["state"]=="measured-image-support"),key=lambda row:canonical([row["component"],row["vertex"]]))
        fit=[row for i,row in enumerate(observed) if i%policy["anchor_holdout_stride"]];held=[row for i,row in enumerate(observed) if i%policy["anchor_holdout_stride"]==0]
        if overrides:
            camera=deepcopy(overrides[proposal["view"]])
            if camera["source"]!=view["reference"]["handle"]:raise OwnedFault("invalid_native_scope","Calibrated camera names another source")
            matrix=camera.get("matrix")
            if not isinstance(matrix,list) or len(matrix)!=3 or any(not isinstance(row,list) or len(row)!=4 or any(type(x) not in (int,float) or not math.isfinite(x) for x in row) for row in matrix):
                raise OwnedFault("invalid_geometry","An actual finite source camera matrix is required")
            camera.update(state="fitted",origin="explicit-source-calibration",epistemic="owner-supplied-camera",calibrationEstablished=False)
        else:camera=fit_camera(fit,held,proposal["model"],policy["camera"],budget)
        acquired.append({"view":proposal["view"],"camera":{**camera,"source":view["reference"]["handle"]},"measurements":measurements,
            "observations":observed,"source":view["reference"],"cameraFitCount":len(fit),"cameraHeldoutCount":len(held)})
    cameras=[row["camera"] for row in acquired];observations=[{**row,"view":view["view"],"partition":"heldout" if view["view"]%policy["surface_holdout_stride"]==policy["surface_holdout_stride"]-1 else "fit"}
        for view in acquired for row in view["observations"]]
    state="unresolved-correspondence-or-camera" if any(camera["state"]!="fitted" for camera in cameras) else "ready-for-independent-surface-fit" if len(views)>=policy["surface_holdout_stride"] else "camera-inferred-insufficient-independent-surface-views"
    return {"state":state,"cameras":cameras,"observations":observations,"views":acquired,"calibration":policy["calibration"],
        "canonicalWrite":False,"unobservedGeometry":"owned-inferred","releaseAcceptance":"pending-independent-geometry-verification"}


def fit_surface(asset,cameras,sources,request,budget):
    """Editable fixed-incidence robust fit matching the native solver's scope."""
    import numpy as np
    count=sum(len(component["vertices"]) for component in asset["components"])
    faces_count=sum(len(component["triangles"]) for component in asset["components"])
    memory=count*1024+faces_count*1024+len(request["observations"])*512+len(cameras)*1024+(64<<10)
    budget.charge(reserve=memory)
    try:
        components=asset["components"];offsets={};original=[];faces=[];edges=set()
        if len(cameras)!=len(sources) or len(cameras)<3 or len({source["sha256"] for source in sources})!=len(sources):
            raise OwnedFault("invalid_native_scope","Surface fitting requires distinct actual calibrated source views")
        for camera,source in zip(cameras,sources):
            if camera["source"]!=source["handle"]:raise OwnedFault("invalid_native_scope","Camera source differs from its actual decoded original")
        for component in components:
            if component["id"] in offsets:raise OwnedFault("invalid_topology","Duplicate editable component identity")
            offset=len(original);offsets[component["id"]]=(offset,len(component["vertices"]));original.extend(component["vertices"])
            for triangle in component["triangles"]:
                if len(triangle)!=3 or len(set(triangle))!=3 or any(type(index) is not int or not 0<=index<len(component["vertices"]) for index in triangle):
                    raise OwnedFault("invalid_topology","Actual surface incidence is invalid")
                face=tuple(offset+index for index in triangle);faces.append(face)
                for index in range(3):edges.add(tuple(sorted((face[index],face[(index+1)%3]))))
        original=np.asarray(original,dtype=np.float64);positions=original.copy();cameras_array=np.asarray([camera["matrix"] for camera in cameras],dtype=np.float64)
        if not np.isfinite(original).all() or cameras_array.shape!=(len(cameras),3,4) or not np.isfinite(cameras_array).all():
            raise OwnedFault("invalid_geometry","Finite actual surface/camera matrices are required")
        def endpoint(row):
            offset,count=offsets[row["component"]];index=row["vertex"]
            if type(index) is not int or not 0<=index<count:raise OwnedFault("invalid_native_scope","Unknown actual editable vertex")
            return offset+index
        def normals(points):return np.asarray([np.cross(points[b]-points[a],points[c]-points[a]) for a,b,c in faces])
        old_normals=normals(original)
        if len(set(tuple(sorted(face)) for face in faces))!=len(faces) or np.any(np.linalg.norm(old_normals,axis=1)<=request["minimumDoubleArea"]):
            raise OwnedFault("invalid_topology","Duplicate or unresolved actual source triangle")
        protected={endpoint(row) for row in request["protected"]};groups=[];seam=set()
        for rows in request["seams"]:
            group=[endpoint(row) for row in rows]
            if len(group)<2 or seam.intersection(group) or len(set(group))!=len(group):raise OwnedFault("invalid_native_scope","Actual seam groups must be disjoint")
            seam.update(group)
            if protected.intersection(group):protected.update(group)
            groups.append(group)
        fit=[];held=[];seen=set();fit_views=set();held_views=set()
        for row in request["observations"]:
            index=endpoint(row);view=row["view"];key=(index,view)
            if key in seen or type(view) is not int or not 0<=view<len(cameras):raise OwnedFault("invalid_native_scope","Duplicate or unknown actual vertex/view pair")
            seen.add(key)
            if row["partition"]=="fit":fit.append((index,view,row));fit_views.add(view)
            elif row["partition"]=="heldout":held.append((index,view,row));held_views.add(view)
            else:raise OwnedFault("invalid_native_scope","Actual independent surface partition is required")
        if len(fit_views)<2 or not held_views or fit_views.intersection(held_views):raise OwnedFault("invalid_native_scope","Independent held-out surface views are required")
        def evaluate(points,observations,derivatives=False,regularize=True):
            gradient=np.zeros_like(points);diagonal=np.zeros_like(points);energy=0.;square=0.;maximum=0.
            for index,view,row in observations:
                budget.charge(work=96);camera=cameras_array[view];h=camera[:,:3]@points[index]+camera[:,3]
                if not np.isfinite(h).all() or h[2]<=request["minimumDepth"]:return None
                image=h[:2]/h[2];sigma=np.asarray(row["sigma"]);residual=(image-row["image"])/sigma
                if not np.isfinite(residual).all() or np.any(sigma<=0):return None
                jacobian=(camera[:2,:3]-image[:,None]*camera[2,:3])/h[2]/sigma[:,None]
                absolute=np.abs(residual);weights=np.minimum(1,request["huberSigma"]/np.maximum(absolute,request["huberSigma"]))
                energy+=float(np.where(absolute>request["huberSigma"],request["huberSigma"]*(absolute-.5*request["huberSigma"]),.5*residual*residual).sum())
                square+=float(residual@residual);maximum=max(maximum,float(np.linalg.norm(residual)))
                if derivatives:gradient[index]+=np.sum((weights*residual)[:,None]*jacobian,axis=0);diagonal[index]+=np.sum(weights[:,None]*jacobian*jacobian,axis=0)
            if regularize:
                for a,b in sorted(edges):
                    budget.charge(work=40);difference=(points[a]-points[b])-(original[a]-original[b]);energy+=.5*request["edgeWeight"]*float(difference@difference)
                    if derivatives:
                        gradient[a]+=request["edgeWeight"]*difference;gradient[b]-=request["edgeWeight"]*difference;diagonal[a]+=request["edgeWeight"];diagonal[b]+=request["edgeWeight"]
                delta=points-original;budget.charge(work=len(points)*16);energy+=.5*request["priorWeight"]*float(np.sum(delta*delta))
                if derivatives:gradient+=request["priorWeight"]*delta;diagonal+=request["priorWeight"]
            if not math.isfinite(energy):return None
            return energy,math.sqrt(square/(2*len(observations))),maximum,gradient,diagonal
        steps=0;termination="iteration-limit"
        for _ in range(request["iterations"]):
            current=evaluate(positions,fit,True)
            if current is None:raise OwnedFault("invalid_geometry","Starting surface cannot project its actual observations")
            energy,_,_,gradient,diagonal=current;delta=-gradient/np.maximum(diagonal,request["priorWeight"])
            if protected:delta[list(protected)]=0
            for group in groups:
                direction=np.zeros(3) if group[0] in protected else -gradient[group].sum(axis=0)/np.maximum(diagonal[group].sum(axis=0),request["priorWeight"])
                delta[group]=direction
            active=[index for index in range(len(positions)) if index not in protected]
            if not active or np.linalg.norm(gradient[active],axis=1).max()<=request["gradientTolerance"]:termination="gradient-tolerance";break
            length=float(np.linalg.norm(delta,axis=1).max());scale=min(1.,request["maximumStep"]/length) if length else 1.;advanced=False
            for _ in range(request["backtracking"]):
                budget.charge(work=len(positions)*20+len(faces)*24);trial=positions+delta*scale;actual_normals=normals(trial)
                valid=np.isfinite(trial).all() and np.all(np.linalg.norm(trial-original,axis=1)<=request["maximumDisplacement"]) and np.all(np.linalg.norm(actual_normals,axis=1)>request["minimumDoubleArea"]) and np.all(np.sum(actual_normals*old_normals,axis=1)>0)
                candidate=evaluate(trial,fit) if valid else None
                if candidate is not None and candidate[0]<energy:positions=trial;steps+=1;advanced=True;break
                scale*=.5
            if not advanced:termination="constrained-stationary";break
        final=evaluate(positions,fit);independent=evaluate(positions,held,regularize=False)
        if final is None or independent is None:raise OwnedFault("invalid_geometry","Final or held-out surface projection is unresolved")
        if final[1]>request["maximumFitRmsSigma"] or independent[1]>request["maximumHeldoutRmsSigma"]:
            return {"state":"unresolved","reason":"independent reprojection tolerance not satisfied","fitRmsSigma":final[1],"heldoutRmsSigma":independent[1],"acceptedIterations":steps,"canonicalWrite":False}
        vertex_normals=np.zeros_like(positions)
        for face,normal in zip(faces,normals(positions)):
            for index in face:vertex_normals[index]+=normal
        lengths=np.linalg.norm(vertex_normals,axis=1)
        if np.any(lengths<=request["minimumDoubleArea"]):raise OwnedFault("invalid_topology","Fitted vertex normal is unresolved")
        vertex_normals/=lengths[:,None];result={**asset,"components":[dict(component) for component in asset["components"]]}
        for component in result["components"]:
            offset,count=offsets[component["id"]];component["vertices"]=positions[offset:offset+count].tolist();component["normals"]=vertex_normals[offset:offset+count].tolist()
        return {"state":"fitted","asset":result,"fitRmsSigma":final[1],"heldoutRmsSigma":independent[1],"fitMaximumSigma":final[2],"heldoutMaximumSigma":independent[2],
            "acceptedIterations":steps,"termination":termination,"fitViews":sorted(fit_views),"heldoutViews":sorted(held_views),"fitObservations":len(fit),"heldoutObservations":len(held),
            "topologyChanged":False,"skinWeightsChanged":False,"canonicalWrite":False,"epistemic":"constrained-image-derived-candidate", "visibilityEstablished":False,"globalOptimalityEstablished":False,"selfIntersectionEstablished":False}
    finally:budget.release(memory)


def infer(model,tokenizer,asset,views,native,native_mask,assets,request,budget):
    from .structured import DecodePolicy,decode_values
    policy=reference_policy(assets["reference_acquisition"])
    decoded=decode_values(model.reference_observation,tokenizer,native,proposal_schema(asset,len(views),policy),
        DecodePolicy(**assets[policy["decode_policy"]]),budget,native_mask=native_mask)
    if not decoded["complete"]:raise OwnedFault("resumable_pause","Actual reference interpretation frontier remains open",decode=decoded)
    values=decoded["values"]
    if not values:raise OwnedFault("unavailable_observation","Owned image observation supplied no complete correspondence proposal")
    if request.get("deterministic") and len(values)!=1:raise OwnedFault("ambiguous","Distinct native correspondence constructions remain",proposals=values)
    best=max(row["log_probability"] for row in values)
    selected=random.Random(request["seed"]).choices(values,[math.exp(row["log_probability"]-best) for row in values])[0]
    result=acquire(asset,views,selected["value"],request.get("reference_cameras",request.get("referenceCameras",[])),policy,budget)
    result["ownedObservationTokens"]=selected["tokens"];return result

//! Bounded robust inverse geometry fit over caller-owned calibrated observations.
//! Optimize editable vertex positions without changing face incidence, UVs,
//! material assignments, skin indices/weights or canonical authority.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

type V3=[f64;3];
type Mat3=[V3;3];
type Camera=[[f64;4];3];
#[path="native_surface_fit_coupled.rs"]mod coupled;
#[path="native_surface_fit_contact.rs"]mod contact;
#[derive(Clone,Copy)]
struct Observation{vertex:usize,view:usize,image:[f64;2],sigma:[f64;2],normal:Option<[f64;2]>}
#[derive(Clone,Copy)]
struct Face{vertices:[usize;3],normal:V3}
struct Policy{iterations:usize,backtracking:usize,regularization:f64,prior:f64,huber:f64,depth:f64,area:f64,
    step:f64,displacement:f64,gradient:f64,fit_rms:f64,held_rms:f64}
fn scalar(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite surface fit scalar".into())}
fn positive(v:&Value)->Result<f64>{let x=scalar(v)?;if x<=0.{return Err("E_RANGE: positive surface fit parameter".into());}Ok(x)}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: surface fit integer")?)?)}
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: surface fit array".into())}
fn fixed<const N:usize>(v:&Value)->Result<[f64;N]>{let row=rows(v)?;if row.len()!=N{return Err("E_TYPE: surface fit vector extent".into());}
    let mut x=[0.;N];for(i,v)in row.iter().enumerate(){x[i]=scalar(v)?;}Ok(x)}
fn add(a:V3,b:V3)->V3{std::array::from_fn(|i|a[i]+b[i])}
fn sub(a:V3,b:V3)->V3{std::array::from_fn(|i|a[i]-b[i])}
fn mul(a:V3,k:f64)->V3{a.map(|x|x*k)}
fn dot(a:V3,b:V3)->f64{(0..3).map(|i|a[i]*b[i]).sum()}
fn cross(a:V3,b:V3)->V3{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn length(a:V3)->f64{a[0].hypot(a[1]).hypot(a[2])}
fn normal(p:&[V3],v:[usize;3])->V3{cross(sub(p[v[1]],p[v[0]]),sub(p[v[2]],p[v[0]]))}
fn endpoint(v:&Value,offsets:&BTreeMap<String,(usize,usize)>)->Result<usize>{
    let id=v["component"].as_str().ok_or("E_TYPE: surface component identity")?;
    let (offset,n)=offsets.get(id).ok_or("E_SCOPE: unknown surface component")?;
    let i=count(&v["vertex"])?;if i>=*n{return Err("E_RANGE: surface vertex index".into());}Ok(*offset+i)
}
fn project(p:V3,c:&Camera,minimum:f64)->Option<([f64;2],[V3;2])>{
    let h:[f64;3]=std::array::from_fn(|i|c[i][3]+(0..3).map(|j|c[i][j]*p[j]).sum::<f64>());
    if h.iter().any(|x|!x.is_finite())||h[2]<=minimum{return None;}
    let image=[h[0]/h[2],h[1]/h[2]];
    let jac:[V3;2]=std::array::from_fn(|i|std::array::from_fn(|j|(c[i][j]-image[i]*c[2][j])/h[2]));
    if image.iter().chain(jac.iter().flatten()).any(|x|!x.is_finite()){None}else{Some((image,jac))}
}
fn evaluation(p:&[V3],original:&[V3],observations:&[Observation],cameras:&[Camera],edges:&[[usize;2]],policy:&Policy,
    mut derivatives:Option<(&mut [V3],&mut [Mat3])>,budget:&mut Budget,cancel:&AtomicBool)->Result<Option<(f64,f64,f64)>>{
    let mut energy=0.;let mut sum=0.;let mut max_residual=0f64;let mut dimensions=0usize;
    for o in observations{
        budget.charge(if derivatives.is_some(){192}else{96},cancel)?;let Some((image,jac))=project(p[o.vertex],&cameras[o.view],policy.depth)else{return Ok(None)};
        let mut squared=0.;
        let count=if o.normal.is_some(){1}else{2};dimensions+=count;
        for k in 0..count{
            let (r,gradient)=if let Some(n)=o.normal{
                ((n[0]*(image[0]-o.image[0])+n[1]*(image[1]-o.image[1]))/o.sigma[0],
                 std::array::from_fn(|i|(n[0]*jac[0][i]+n[1]*jac[1][i])/o.sigma[0]))
            }else{((image[k]-o.image[k])/o.sigma[k],jac[k].map(|v|v/o.sigma[k]))};
            let a=r.abs();squared+=r*r;
            let w=if a>policy.huber{policy.huber/a}else{1.};
            energy+=if a>policy.huber{policy.huber*(a-0.5*policy.huber)}else{0.5*r*r};
            if let Some((g,h))=derivatives.as_mut(){
                let row=gradient;
                for j in 0..3{
                    g[o.vertex][j]+=w*r*row[j];
                    for l in j..3{
                        let value=(w*row[j])*row[l];
                        h[o.vertex][j][l]+=value;
                        if j!=l{h[o.vertex][l][j]+=value;}
                    }
                }
            }
        }
        sum+=squared;max_residual=max_residual.max(squared.sqrt());
    }
    for &[a,b] in edges{
        budget.charge(40,cancel)?;
        let r=sub(sub(p[a],p[b]),sub(original[a],original[b]));
        energy+=0.5*policy.regularization*dot(r,r);
        if let Some((g,_))=derivatives.as_mut(){for k in 0..3{
            let x=policy.regularization*r[k];g[a][k]+=x;g[b][k]-=x;
        }}
    }
    for i in 0..p.len(){
        budget.charge(16,cancel)?;
        let r=sub(p[i],original[i]);energy+=0.5*policy.prior*dot(r,r);
        if let Some((g,h))=derivatives.as_mut(){for k in 0..3{g[i][k]+=policy.prior*r[k];h[i][k][k]+=policy.prior;}}
    }
    let rms=(sum/dimensions.max(1)as f64).sqrt();
    if !energy.is_finite()||!rms.is_finite()||!max_residual.is_finite(){return Ok(None);}
    Ok(Some((energy,rms,max_residual)))
}
fn valid(p:&[V3],original:&[V3],faces:&[Face],policy:&Policy,budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
    for(i,v)in p.iter().enumerate(){
        budget.charge(12,cancel)?;
        if v.iter().any(|x|!x.is_finite())||length(sub(*v,original[i]))>policy.displacement{return Ok(false);}
    }
    for f in faces{
        budget.charge(24,cancel)?;let n=normal(p,f.vertices);
        if !length(n).is_finite()||length(n)<=policy.area||dot(n,f.normal)<=0.{return Ok(false);}
    }
    Ok(true)
}
#[derive(Clone,Copy,Default)]
struct Support{gram:[[f64;3];3],fit:usize,heldout:usize,worst_fit:f64,worst_heldout:f64}
fn local_support(p:&[V3],fit:&[Observation],heldout:&[Observation],cameras:&[Camera],depth:f64,rank:f64,
    fit_limit:f64,held_limit:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    b.reserve(u64::try_from(p.len())?.checked_mul(1024).ok_or("E_LIMIT: actual per-vertex fit proof state")?)?;
    let mut support=vec![Support::default();p.len()];
    for (measured,independent) in [(fit,false),(heldout,true)]{
        for o in measured{
            b.charge(96,c)?;if o.normal.is_some(){continue;}
            let Some((image,jac))=project(p[o.vertex],&cameras[o.view],depth)else{continue;};
            let row=&mut support[o.vertex];
            let error=((image[0]-o.image[0])/o.sigma[0]).hypot((image[1]-o.image[1])/o.sigma[1]);
            if independent{row.heldout+=1;row.worst_heldout=row.worst_heldout.max(error);continue;}
            row.fit+=1;row.worst_fit=row.worst_fit.max(error);
            for axis in 0..2{
                // Numerical rank is about angular support, not how small a
                // user made the nominal sigma. Normalize each observed row.
                let n=length(jac[axis]);if !n.is_finite()||n<=0.{continue;}
                let unit=mul(jac[axis],1./n);
                for i in 0..3{for j in 0..3{row.gram[i][j]+=unit[i]*unit[j];}}
            }
        }
    }
    let mut rows_out=Vec::new();rows_out.try_reserve_exact(p.len())?;
    for (vertex,row) in support.into_iter().enumerate(){
        b.charge(64,c)?;
        let trace=(0..3).map(|k|row.gram[k][k]).sum::<f64>();
        let normalized=row.gram.map(|v|if trace>0.{mul(v,1./trace)}else{[0.;3]});
        let rank_ratio=dot(normalized[0],cross(normalized[1],normalized[2])).max(0.);
        let classification=if row.fit==0{"unobserved"}
            else if row.fit<2||!rank_ratio.is_finite()||rank_ratio<rank{"rank-deficient"}
            else if row.worst_fit>fit_limit{"fitting-point-disagrees"}
            else if row.heldout==0{"fit-only"}
            else if row.worst_heldout>held_limit{"heldout-point-disagrees"}
            else{"heldout-point-supported"};
        rows_out.push(json!({"vertex":vertex,"state":classification,
            "fitViews":row.fit,"heldoutViews":row.heldout,"normalizedFitRankDeterminant":rank_ratio,
            "worstFitSigma":(row.fit>0).then_some(row.worst_fit),
            "worstHeldoutSigma":(row.heldout>0).then_some(row.worst_heldout)}));
    }
    Ok(rows_out)
}

fn camera_origin(camera:&Camera)->Option<V3>{
    let rows: [V3;3]=camera.map(|r|[r[0],r[1],r[2]]);
    let a=cross(rows[1],rows[2]);let z=cross(rows[2],rows[0]);let q=cross(rows[0],rows[1]);
    let determinant=dot(rows[0],a);
    if !determinant.is_finite()||determinant.abs()<=1.0e-12*rows.into_iter().map(length).product::<f64>(){return None;}
    let center=mul(add(add(mul(a,-camera[0][3]),mul(z,-camera[1][3])),mul(q,-camera[2][3])),1./determinant);
    center.iter().all(|n|n.is_finite()).then_some(center)
}

struct Bundle<'a>{sweeps:usize,views:Vec<usize>,locked:Vec<usize>,minimum_improvement:f64,maximum_drift:f64,
    maximum_anchors:usize,policy:&'a Value}
fn bundle<'a>(request:&'a Value,cameras:&[Camera],descriptors:&[Value],fit:&BTreeSet<usize>,held:&BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<Option<Bundle<'a>>>{
    let config=&request["bundleAdjustment"];
    if config.is_null(){return Ok(None);}
    if config["schema"]!="asterion.native-locked-gauge-bundle-fit/1"{return Err("E_TYPE: actual bounded camera-surface bundle policy".into());}
    let sweeps=count(&config["maximumSweeps"])?;let max_anchors=count(&config["maximumAnchorsPerCamera"])?;
    if sweeps==0||max_anchors<6{return Err("E_RANGE: actual projective bundle work grant".into());}
    let gauge=positive(&config["minimumFixedCameraBaselineMetres"])?;
    let min=positive(&config["minimumRobustImprovement"])?;let drift=positive(&config["maximumUpdatePixels"])?;
    let mut locked=Vec::new();let mut views=Vec::new();
    b.reserve(u64::try_from(cameras.len())?.checked_mul(96).ok_or("E_LIMIT: camera bundle partition map")?)?;
    for (i,row) in descriptors.iter().enumerate(){
        b.charge(1,c)?;
        if fit.contains(&i)&&row["origin"]=="explicit-source-calibration"&&camera_origin(&cameras[i]).is_some(){locked.push(i);}
        if fit.contains(&i)&&!held.contains(&i)&&row["origin"]!="explicit-source-calibration"&&row["model"]=="perspective"{views.push(i);}
    }
    if views.is_empty(){return Ok(None);}
    let mut baseline=false;
    for &i in &locked{for &j in &locked{
        b.charge(48,c)?;
        if j>i&&camera_origin(&cameras[i]).zip(camera_origin(&cameras[j])).is_some_and(|(a,z)|length(sub(a,z))>=gauge){
            baseline=true;break;
        }
    }if baseline{break;}}
    if !baseline{return Ok(None);}
    Ok(Some(Bundle{sweeps,views,locked,minimum_improvement:min,maximum_drift:drift,
         maximum_anchors:max_anchors,policy:&config["cameraPolicy"]}))
}

fn bundle_step(points:&[V3],original:&[V3],fit:&[Observation],cameras:&mut [Camera],seed_cameras:&[Camera],
    edges:&[[usize;2]],policy:&Policy,mode:&Bundle<'_>,accepted:&mut BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let mut changes=0usize;
    for &view in &mode.views{
        b.charge(1,c)?;
        let mut count=0usize;
        for row in fit{b.charge(1,c)?;if row.view==view&&row.normal.is_none(){count+=1;}}
        if count<6||count>mode.maximum_anchors{continue;}
        let candidate=b.with_live_scope(|b|->Result<Option<Camera>>{
            b.reserve(u64::try_from(count)?.checked_mul(1024).ok_or("E_LIMIT: actual fitting-only bundle anchors")?)?;
            let anchors=Value::Array(fit.iter().filter(|row|row.view==view&&row.normal.is_none()).map(|row|{
                json!({"point":points[row.vertex],"image":row.image,"sigma":row.sigma})
            }).collect());
            let proposal=super::camera_fit::estimate(&anchors,"perspective",mode.policy,b,c)?;
            if proposal["state"]!="estimated"{return Ok(None);}
            let array=rows(&proposal["matrix"])?;
            if array.len()!=3{return Err("E_NUMERIC: actual estimated camera matrix extent".into());}
            let candidate=[fixed(&array[0])?,fixed(&array[1])?,fixed(&array[2])?];
            if camera_origin(&candidate).is_none(){return Ok(None);}
            for sample in fit.iter().filter(|row|row.view==view&&row.normal.is_none()){
                b.charge(96,c)?;
                let position=points[sample.vertex];
                let Some((a,_))=project(position,&seed_cameras[view],policy.depth)else{return Ok(None);};
                let Some((z,_))=project(position,&candidate,policy.depth)else{return Ok(None);};
                if (a[0]-z[0]).hypot(a[1]-z[1])>mode.maximum_drift{return Ok(None);}
            }
            Ok(Some(candidate))
        })?;
        let Some(candidate)=candidate else{continue};
        let Some((before,_,_))=evaluation(points,original,fit,cameras,edges,policy,None,b,c)?else{continue;};
        let previous=std::mem::replace(&mut cameras[view],candidate);
        let after=evaluation(points,original,fit,cameras,edges,policy,None,b,c)?;
        if after.is_some_and(|(cost,_,_)|before-cost>mode.minimum_improvement){
            if accepted.insert(view){b.reserve(128)?;}
            changes+=1;
        }else{cameras[view]=previous;}
    }
    Ok(changes)
}

// Calibrated image equations constrain the actual metric displacement
// before nonlinear fitting. Solving in displacement coordinates avoids
// unnecessary cancellation for a translated model. This initialization
// has no held-out argument and cannot use independent acceptance evidence.
#[derive(Clone,Copy)]
struct SeedNormal{gram:Mat3,rhs:V3,sigma:f64,first_view:Option<usize>,multiple_views:bool}
impl Default for SeedNormal{
    fn default()->Self{Self{gram:[[0.;3];3],rhs:[0.;3],sigma:f64::INFINITY,first_view:None,multiple_views:false}}
}
fn solve_seed(mut a:[[f64;4];3],rank:f64)->Option<V3>{
    for k in 0..3{
        let pivot=(k..3).max_by(|i,j|a[*i][k].abs().total_cmp(&a[*j][k].abs()))?;
        a.swap(k,pivot);
        let diagonal=a[k][k];
        if !diagonal.is_finite()||diagonal.abs()<=rank{return None;}
        for i in k+1..3{
            let factor=a[i][k]/diagonal;
            for j in k+1..4{a[i][j]-=factor*a[k][j];}
        }
    }
    let mut x=[0.;3];
    for i in (0..3).rev(){
        x[i]=(a[i][3]-(i+1..3).map(|k|a[i][k]*x[k]).sum::<f64>())/a[i][i];
    }
    x.iter().all(|n|n.is_finite()).then_some(x)
}
// Infer a local rigid frame from only existing neighboring metric support.
// No K01 anatomy is fabricated: the source topology determines which points
// can share this transform. Reject collinear or inconsistent anchor groups.
fn rigid_neighbour_prediction(point:V3,anchors:&[(V3,V3)],b:&mut Budget,c:&AtomicBool)->Result<Option<(V3,f64)>>{
    if anchors.len()<3{return Ok(None);}
    let farthest=|from:usize,b:&mut Budget|->Result<usize>{
        let mut best=from;let mut distance=0.;
        for(i,q)in anchors.iter().enumerate(){b.charge(12,c)?;let d=length(sub(q.0,anchors[from].0));
            if d>distance{distance=d;best=i;}}
        Ok(best)
    };
    let i=farthest(0,b)?;let j=farthest(i,b)?;
    let (a,z)=(anchors[i].0,anchors[j].0);let span=length(sub(z,a));
    if !span.is_finite()||span<=0.{return Ok(None);}
    let mut third=i;let mut height=0.;
    let Some(axis)=normalized(sub(z,a))else{return Ok(None);};
    for(k,q)in anchors.iter().enumerate(){b.charge(24,c)?;let h=length(cross(axis,sub(q.0,a)));
        if h>height{height=h;third=k;}}
    if !height.is_finite()||height<=span*1e-4{return Ok(None);}
    let frame=|a:V3,z:V3,q:V3|->Option<SurfaceFrame>{
        let u=normalized(sub(z,a))?;let n=normalized(cross(u,sub(q,a)))?;
        Some(SurfaceFrame{u,v:cross(n,u),n})
    };
    let Some(source)=frame(a,z,anchors[third].0)else{return Ok(None);};
    let (ta,tz,tq)=(anchors[i].1,anchors[j].1,anchors[third].1);
    let Some(target)=frame(ta,tz,tq)else{return Ok(None);};
    // Center on all actual anchor points, not only the selected triangle.
    let mut source_center=[0.;3];let mut target_center=[0.;3];
    for &(x,y) in anchors{b.charge(6,c)?;source_center=add(source_center,mul(x,1./anchors.len()as f64));
        target_center=add(target_center,mul(y,1./anchors.len()as f64));}
    let transform=|x:V3|add(target_center,source.rotate(target,sub(x,source_center)));
    for &(x,y) in anchors{
        b.charge(48,c)?;
        let error=length(sub(transform(x),y));
        // A flexible, contradictory or incorrectly associated region has
        // no local rigid authority. Leave it to the existing coupled fit.
        if !error.is_finite()||error>0.08*span{return Ok(None);}
    }
    let prediction=transform(point);
    Ok(prediction.iter().all(|n|n.is_finite()).then_some((sub(prediction,point),span)))
}

fn propagate_rigid_neighbours(original:&[V3],edges:&[[usize;2]],group:&[Option<usize>],protected:&[bool],
    direct:&[V3],supported:&[bool],policy:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<V3>,usize)>{
    if supported.iter().all(|v|*v)||edges.is_empty(){return Ok((direct.to_vec(),0));}
    let workspace=(original.len()as u64).checked_mul(96).and_then(|n|n.checked_add((edges.len()as u64).checked_mul(64)?))
        .ok_or("E_LIMIT: topology-local metric propagation")?;
    // The existing direct fit remains useful on a constrained device;
    // do not allocate another entire incidence map when no room remains.
    if workspace>b.max_bytes.saturating_sub(b.live_bytes){return Ok((direct.to_vec(),0));}
    b.with_live_scope(|b|{
        b.reserve(workspace)?;
        let mut adjacency=vec![Vec::<usize>::new();original.len()];
        for &[a,z] in edges{b.charge(4,c)?;adjacency[a].push(z);adjacency[z].push(a);}
        let mut aggregate=vec![None::<(V3,V3,usize,f64,bool)>;direct.len()];
        for(i,&point)in original.iter().enumerate(){
            b.charge(4,c)?;
            let Some(g)=group[i]else{continue;};
            if supported[g]{continue;}
            let mut anchors=Vec::new();
            for &j in &adjacency[i]{
                b.charge(12,c)?;
                let measured=if protected[j]{Some([0.;3])}else{group[j].filter(|&k|supported[k]).map(|k|direct[k])};
                if let Some(delta)=measured{anchors.push((original[j],add(original[j],delta)));}
            }
            let Some((mut delta,span))=rigid_neighbour_prediction(point,&anchors,b,c)?else{continue;};
            let size=length(delta);let limit=policy.step.min(policy.displacement);
            if size>limit{delta=mul(delta,limit/size);}
            match &mut aggregate[g]{
                None=>aggregate[g]=Some((delta,delta,1,span,false)),
                Some((first,sum,count,previous_span,conflict))=>{
                    if length(sub(*first,delta))>0.08*span.min(*previous_span){*conflict=true;}
                    *sum=add(*sum,delta);*count+=1;*previous_span=previous_span.min(span);
                }
            }
        }
        let mut out=direct.to_vec();let mut inferred=0usize;
        for (i,row)in aggregate.into_iter().enumerate(){
            b.charge(4,c)?;
            if let Some((_,sum,count,_,false))=row{
                let delta=mul(sum,1./count as f64);
                if length(delta)>0.{out[i]=delta;inferred+=1;}
            }
        }
        Ok((out,inferred))
    })
}

fn triangulated_seed(original:&[V3],fit:&[Observation],cameras:&[Camera],edges:&[[usize;2]],faces:&[Face],
    protected:&[bool],seams:&[Vec<usize>],p:&mut Vec<V3>,policy:&Policy,rank:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        b.reserve((original.len()as u64).checked_mul(240).ok_or("E_LIMIT: actual multiview seed workspace")?)?;
        // A seam receives the SAME displacement, not independently
        // triangulated endpoints that would tear an unobserved chart.
        let mut group=vec![None;original.len()];let mut groups=0usize;
        for seam in seams{
            b.charge(seam.len()as u64,c)?;
            if protected[seam[0]]{continue;}
            for &i in seam{group[i]=Some(groups);}
            groups+=1;
        }
        for i in 0..original.len(){
            b.charge(1,c)?;
            if !protected[i]&&group[i].is_none(){group[i]=Some(groups);groups+=1;}
        }
        let mut rows=vec![SeedNormal::default();groups];
        for o in fit{
            b.charge(4,c)?;if o.normal.is_some(){continue;}
            if let Some(i)=group[o.vertex]{rows[i].sigma=rows[i].sigma.min(o.sigma[0]).min(o.sigma[1]);}
        }
        for o in fit{
            b.charge(128,c)?;if o.normal.is_some(){continue;}
            let Some(i)=group[o.vertex]else{continue;};
            let camera=cameras[o.view];let row=&mut rows[i];let mut used=false;
            for axis in 0..2{
                let coefficient=std::array::from_fn::<_,3,_>(|k|camera[axis][k]-o.image[axis]*camera[2][k]);
                let constant=camera[axis][3]-o.image[axis]*camera[2][3];
                let extent=length(coefficient);
                if !extent.is_finite()||extent<=0.{continue;}
                let normal=mul(coefficient,1./extent);
                let rhs=-(constant/extent+dot(normal,original[o.vertex]));
                let weight=(row.sigma/o.sigma[axis]).powi(2);
                if !rhs.is_finite()||!weight.is_finite()||weight<=0.{continue;}
                for j in 0..3{
                    row.rhs[j]+=weight*normal[j]*rhs;
                    for k in 0..3{row.gram[j][k]+=weight*normal[j]*normal[k];}
                }
                used=true;
            }
            if used{
                if let Some(first)=row.first_view{row.multiple_views|=first!=o.view;}else{row.first_view=Some(o.view);}
            }
        }
        let mut supported=0usize;let mut directions=vec![[0.;3];groups];let mut rank_supported=vec![false;groups];
        for (i,row) in rows.iter().enumerate(){
            b.charge(128,c)?;
            if !row.multiple_views{continue;}
            let trace=(0..3).map(|k|row.gram[k][k]).sum::<f64>();
            if !trace.is_finite()||trace<=0.{continue;}
            let gram=row.gram.map(|v|mul(v,1./trace));
            let determinant=dot(gram[0],cross(gram[1],gram[2]));
            if !determinant.is_finite()||determinant<rank{continue;}
            let augmented=std::array::from_fn(|j|[gram[j][0],gram[j][1],gram[j][2],row.rhs[j]/trace]);
            let Some(mut delta)=solve_seed(augmented,rank)else{continue;};
            let size=length(delta);
            if !size.is_finite(){continue;}
            let limit=policy.step.min(policy.displacement);
            if size>limit{delta=mul(delta,limit/size);}
            directions[i]=delta;supported+=1;rank_supported[i]=true;
        }
        let initial=evaluation(original,original,fit,cameras,edges,policy,None,b,c)?;
        let mut summary=json!({"method":"rank-supported calibrated multiview displacement proposal",
            "fitOnly":true,"heldoutUsedForInitialization":false,"rankSupportedGroups":supported,"accepted":false,
            "initialFitRmsSigma":initial.map(|v|v.1),"acceptedFraction":null});
        if supported==0{return Ok(summary);}
        let (propagated,inferred)=propagate_rigid_neighbours(original,edges,&group,protected,&directions,&rank_supported,policy,b,c)?;
        summary["proposedTopologyNeighbourGroups"]=json!(inferred);
        summary["acceptedTopologyNeighbourGroups"]=json!(0);
        let mut fraction=1.;
        for _ in 0..policy.backtracking{
            b.charge((original.len()as u64).saturating_mul(8),c)?;
            let mut best=None::<(Vec<V3>,(f64,f64,f64),usize)>;
            // Always retain the direct triangulated alternative. The
            // inferred topology-supported candidate wins only on the same
            // actual fit and regularization objective, not its own claim.
            let alternatives=[(&directions,0),(&propagated,inferred)];
            for (field,neighbours) in alternatives.into_iter().take(if inferred>0{2}else{1}){
                let trial=original.iter().enumerate().map(|(i,&point)|{
                    group[i].map_or(point,|j|add(point,mul(field[j],fraction)))
                }).collect::<Vec<_>>();
                if !valid(&trial,original,faces,policy,b,c)?{continue;}
                if let Some(next)=evaluation(&trial,original,fit,cameras,edges,policy,None,b,c)?{
                    if initial.is_none_or(|old|next.0<old.0)&&best.as_ref().is_none_or(|row|next.0<row.1.0){
                        best=Some((trial,next,neighbours));
                    }
                }
            }
            if let Some((trial,next,neighbours))=best{
                *p=trial;summary["accepted"]=json!(true);summary["acceptedFraction"]=json!(fraction);
                summary["seededFitRmsSigma"]=json!(next.1);summary["acceptedTopologyNeighbourGroups"]=json!(neighbours);
                break;
            }
            fraction*=0.5;
        }
        Ok(summary)
    })
}

// A fitted surface's tangent frame must follow its real deformation.
// Merely averaging new normals discards authored shading and leaves an old
// tangent pointing across a rotated UV surface. Recover a local rigid frame
// from the actual original/fitted face normals and all incident edge rays,
// including tangential twist which normal-only alignment cannot observe.
#[derive(Clone,Copy)]
struct SurfaceFrame{u:V3,v:V3,n:V3}
fn normalized(a:V3)->Option<V3>{
    let scale=a.iter().map(|n|n.abs()).fold(0.,f64::max);
    if scale==0.||!scale.is_finite(){return None;}
    let v=a.map(|n|n/scale);let n=length(v);
    Some(mul(v,1./n))
}
fn shading_frame(n:V3)->Result<SurfaceFrame>{
    let n=normalized(n).ok_or("E_TOPOLOGY: unresolved fitted vertex normal")?;
    let axis=(0..3).min_by(|a,z|n[*a].abs().total_cmp(&n[*z].abs())).unwrap();
    let mut helper=[0.;3];helper[axis]=1.;
    let u=normalized(cross(helper,n)).ok_or("E_GEOMETRY: actual surface tangent frame")?;
    Ok(SurfaceFrame{u,v:cross(n,u),n})
}
impl SurfaceFrame{
    fn twist(self,angle:f64)->Self{
        let (sin,cos)=angle.sin_cos();
        Self{u:add(mul(self.u,cos),mul(self.v,sin)),v:add(mul(self.u,-sin),mul(self.v,cos)),n:self.n}
    }
    fn direction(self,a:V3)->[f64;2]{[dot(self.u,a),dot(self.v,a)]}
    fn rotate(self,to:Self,a:V3)->V3{
        add(add(mul(to.u,dot(self.u,a)),mul(to.v,dot(self.v,a))),mul(to.n,dot(self.n,a)))
    }
}
struct Shading{source:Vec<SurfaceFrame>,target:Vec<SurfaceFrame>,supported:usize}
fn shading_frames(original:&[V3],p:&[V3],faces:&[Face],edges:&[[usize;2]],area:f64,b:&mut Budget,c:&AtomicBool)->Result<Shading>{
    let mut before=vec![[0.;3];p.len()];let mut after=before.clone();
    for f in faces{
        b.charge(48,c)?;
        let nv=normal(p,f.vertices);
        for i in f.vertices{before[i]=add(before[i],f.normal);after[i]=add(after[i],nv);}
    }
    let mut source=Vec::with_capacity(p.len());let mut target=Vec::with_capacity(p.len());
    for (a,z) in before.into_iter().zip(after){
        b.charge(64,c)?;
        if length(a)<=area||length(z)<=area{return Err("E_TOPOLOGY: unresolved fitted vertex normal".into());}
        source.push(shading_frame(a)?);target.push(shading_frame(z)?);
    }
    let mut cross_covariance=vec![[0.;2];p.len()];
    for &[a,z] in edges{
        b.charge(96,c)?;
        let Some(old)=normalized(sub(original[z],original[a]))else{continue;};
        let Some(new)=normalized(sub(p[z],p[a]))else{continue;};
        for i in [a,z]{
            let u=source[i].direction(old);let v=target[i].direction(new);
            let scale=u[0].hypot(u[1])*v[0].hypot(v[1]);
            if !scale.is_finite()||scale<=64.*f64::EPSILON{continue;}
            // The product of tangential supports is a natural geometric
            // confidence: a near-normal edge cannot decide tangent twist.
            cross_covariance[i][0]+=u[0]*v[0]+u[1]*v[1];
            cross_covariance[i][1]+=u[0]*v[1]-u[1]*v[0];
        }
    }
    let mut supported=0usize;
    for (i,[a,z]) in cross_covariance.into_iter().enumerate(){
        b.charge(24,c)?;
        let mass=a.hypot(z);
        if mass.is_finite()&&mass>64.*f64::EPSILON{
            target[i]=target[i].twist(z.atan2(a));supported+=1;
        }else{
            // Vanishing/contradictory tangent evidence has no twist. The
            // orthogonal projection of the source frame specifies the
            // minimum available tangent change instead of a world-axis
            // discontinuity in a nearly normal local fan.
            let projected=sub(source[i].u,mul(target[i].n,dot(source[i].u,target[i].n)));
            if let Some(u)=normalized(projected){target[i].u=u;target[i].v=cross(target[i].n,u);}
        }
    }
    Ok(Shading{source,target,supported})
}
impl Shading{
    fn transport(&self,component:&mut Value,offset:usize,n:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize,usize)>{
        let normals=component["normals"].as_array().filter(|v|v.len()==n);
        let tangents=component["tangents"].as_array().filter(|v|v.len()==n);
        let mut next_normals=Vec::with_capacity(n);let mut next_tangents=Vec::new();
        let mut authored=0usize;let mut carried=0usize;let mut unresolved=0usize;
        for i in 0..n{
            b.charge(96,c)?;
            let index=offset+i;let a=self.source[index];let z=self.target[index];
            let normal=if let Some(original)=normals.and_then(|rows|fixed::<3>(&rows[i]).ok()).and_then(normalized){
                authored+=1;normalized(a.rotate(z,original)).unwrap_or(z.n)
            }else{z.n};
            next_normals.push(normal);
            if let Some(tangents)=tangents{
                if let Some(original)=fixed::<4>(&tangents[i]).ok().filter(|v|v[3]==1.||v[3]==-1.){
                    let rotated=a.rotate(z,[original[0],original[1],original[2]]);
                    let along_normal=dot(rotated,normal);
                    if let Some(t)=normalized(sub(rotated,mul(normal,along_normal))){
                        next_tangents.push([t[0],t[1],t[2],original[3]]);carried+=1;continue;
                    }
                }
                // A tangent accessor must be whole and valid. If its
                // authored vector is unresolved, use the actual fitted
                // surface tangent orthogonal to the transported normal,
                // preserving known handedness rather than stale vectors.
                let sign=fixed::<4>(&tangents[i]).ok().filter(|v|v[3]==1.||v[3]==-1.).map(|v|v[3]);
                if let Some(sign)=sign{
                    let t=normalized(sub(z.u,mul(normal,dot(z.u,normal))))
                        .or_else(||normalized(sub(z.v,mul(normal,dot(z.v,normal))))).ok_or("E_GEOMETRY: fitted tangent frame unresolved")?;
                    next_tangents.push([t[0],t[1],t[2],sign]);unresolved+=1;
                }else{unresolved+=1;}
            }
        }
        let has_tangents=tangents.is_some();
        component["normals"]=json!(next_normals);
        if has_tangents&&next_tangents.len()==n{component["tangents"]=json!(next_tangents);}
        else if has_tangents{
            // No invented UV handedness. Conventional GLB can derive
            // tangents from its verified UV layout when this prior lane
            // was incomplete; don't publish a malformed tangent accessor.
            component["tangents"]=Value::Null;
            carried=0;
        }
        Ok((authored,carried,unresolved))
    }
}

fn witness(reason:&str,fit:f64,held:f64,steps:usize)->Value{json!({"state":"unresolved","reason":reason,
    "fitRmsSigma":fit,"heldoutRmsSigma":held,"acceptedIterations":steps,"canonicalWrite":false})}

pub fn fit(asset:&Value,camera_values:&Value,handles:&Value,request:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    fit_inner(asset,camera_values,handles,request,false,budget,cancel)
}
/// Ordinary E03 reference refinement can repair an unsupported changed
/// contact before its untouched heldout source is evaluated. Generic
/// calibrated fit retains its existing exact caller-owned workflow.
pub(super) fn fit_reference_contact(asset:&Value,camera_values:&Value,handles:&Value,request:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    fit_inner(asset,camera_values,handles,request,true,budget,cancel)
}
fn fit_inner(asset:&Value,camera_values:&Value,handles:&Value,request:&Value,correct_contact:bool,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let policy=Policy{iterations:count(&request["iterations"])?,backtracking:count(&request["backtracking"])?,regularization:positive(&request["edgeWeight"])?,
        prior:positive(&request["priorWeight"])?,huber:positive(&request["huberSigma"])?,depth:positive(&request["minimumDepth"])?,
        area:positive(&request["minimumDoubleArea"])?,step:positive(&request["maximumStep"])?,displacement:positive(&request["maximumDisplacement"])?,
        gradient:positive(&request["gradientTolerance"])?,fit_rms:positive(&request["maximumFitRmsSigma"])?,held_rms:positive(&request["maximumHeldoutRmsSigma"])?};
    if policy.iterations==0||policy.backtracking==0{return Err("E_RANGE: nonzero iterative fit bounds".into());}
    let components=rows(&asset["components"])?;let cam=rows(camera_values)?;let sources=rows(handles)?;
    let observations=rows(&request["observations"])?;
    if cam.len()!=sources.len()||cam.len()<3||components.is_empty()||observations.is_empty(){return Err("E_SCOPE: fit requires calibrated fitting and separate held-out source views".into());}
    let n=components.iter().try_fold(0usize,|sum,c|->Result<usize>{sum.checked_add(rows(&c["vertices"])?.len()).ok_or_else(||"E_LIMIT: surface extent".into())})?;
    let m=components.iter().try_fold(0usize,|sum,c|->Result<usize>{sum.checked_add(rows(&c["triangles"])?.len()).ok_or_else(||"E_LIMIT: face extent".into())})?;
    let bytes=(n as u64).checked_mul(1024).and_then(|v|v.checked_add((m as u64).checked_mul(1024)?))
        .and_then(|v|v.checked_add((observations.len()as u64).checked_mul(512)?))
        .and_then(|v|v.checked_add((cam.len()as u64).checked_mul(1024)?))
        .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: surface fit workspace")?;
    let asset_bytes=crate::native_program::value_bytes(asset,budget.max_bytes,0)?;
    budget.reserve(bytes.checked_add(asset_bytes.checked_mul(2).ok_or("E_LIMIT: retained editable asset")?).ok_or("E_LIMIT: fit output")?)?;
    let mut cameras=Vec::new();let mut unique=BTreeSet::new();
    for(i,c)in cam.iter().enumerate(){
        budget.charge(32,cancel)?;
        if c["source"]!=sources[i]["handle"]{return Err("E_SCOPE: camera source pin differs from decoded reference".into());}
        // Deduplicate verified bytes, not aliases of one image. Distinct
        // content is necessary but does not establish statistical independence.
        let key=sources[i]["sha256"].as_str().filter(|h|h.len()==64&&h.bytes().all(|b|b.is_ascii_hexdigit()))
            .ok_or("E_INTEGRITY: verified reference content digest")?;
        if !unique.insert(key){return Err("E_SCOPE: repeated calibrated source content".into());}
        let a=rows(&c["matrix"])?;if a.len()!=3{return Err("E_TYPE: calibrated camera 3x4".into());}
        cameras.push([fixed(&a[0])?,fixed(&a[1])?,fixed(&a[2])?]);
    }
    let mut original=Vec::with_capacity(n);let mut faces=Vec::with_capacity(m);let mut offsets=BTreeMap::new();let mut edges=BTreeSet::new();
    let mut domains=if correct_contact&&components.len()>1{Some(Vec::with_capacity(m))}else{None};
    for (domain,c) in components.iter().enumerate(){
        let id=c["id"].as_str().ok_or("E_TYPE: component identity")?;
        let vertices=rows(&c["vertices"])?;let triangles=rows(&c["triangles"])?;
        let offset=original.len();if vertices.len()<3||triangles.is_empty()||offsets.insert(id.to_owned(),(offset,vertices.len())).is_some(){
            return Err("E_TOPOLOGY: unique nonempty editable component".into());}
        for v in vertices{budget.charge(3,cancel)?;original.push(fixed(v)?);}
        let mut incidence=BTreeSet::new();
        for row in triangles{
            budget.charge(40,cancel)?;let a=rows(row)?;if a.len()!=3{return Err("E_TOPOLOGY: triangle incidence".into());}
            let mut ids=[count(&a[0])?,count(&a[1])?,count(&a[2])?];if ids.iter().any(|i|*i>=vertices.len()){return Err("E_RANGE: triangle index".into());}
            for i in &mut ids{*i+=offset;}let mut key=ids;key.sort_unstable();
            if key[0]==key[1]||key[1]==key[2]||!incidence.insert(key){return Err("E_TOPOLOGY: duplicate or degenerate triangle incidence".into());}
            let nv=normal(&original,ids);
            if !length(nv).is_finite()||length(nv)<=policy.area{return Err("E_TOPOLOGY: source face area".into());}
            faces.push(Face{vertices:ids,normal:nv});if let Some(roster)=&mut domains{roster.push(domain);}
            for i in 0..3{let mut edge=[ids[i],ids[(i+1)%3]];edge.sort_unstable();edges.insert(edge);}
        }
    }
    let edges:Vec<_>=edges.into_iter().collect();let mut protected=vec![false;n];
    for v in rows(&request["protected"])?{budget.charge(1,cancel)?;protected[endpoint(v,&offsets)?]=true;}
    let mut groups=Vec::<Vec<usize>>::new();let mut used=BTreeSet::new();
    for g in rows(&request["seams"])?{
        let mut group=Vec::new();for v in rows(g)?{
            budget.charge(1,cancel)?;let i=endpoint(v,&offsets)?;
            if !used.insert(i){return Err("E_SCOPE: seam groups must be disjoint".into());}group.push(i);
        }
        if group.len()<2{return Err("E_SCOPE: seam requires at least two vertices".into());}
        if group.iter().any(|&i|protected[i]){for &i in &group{protected[i]=true;}}
        groups.push(group);
    }
    let mut fit=Vec::new();let mut heldout=Vec::new();let mut keys=BTreeSet::new();let mut fit_views=BTreeSet::new();let mut held_views=BTreeSet::new();
    for row in observations{
        budget.charge(16,cancel)?;
        let vertex=endpoint(row,&offsets)?;let view=count(&row["view"])?;
        if view>=cameras.len()||!keys.insert((vertex,view)){return Err("E_SCOPE: duplicate or unknown vertex-view correspondence".into());}
        let sigma=fixed::<2>(&row["sigma"])?;if sigma.iter().any(|x|*x<=0.){return Err("E_RANGE: observation uncertainty".into());}
        let normal=row.get("normal").filter(|v|!v.is_null()).map(fixed::<2>).transpose()?;
        if normal.is_some_and(|n|(n[0].hypot(n[1])-1.).abs()>1e-8)||normal.is_some()&&row["partition"]!="fit"{
            return Err("E_SCOPE: finite unit fitting-only silhouette contour normal".into());
        }
        let o=Observation{vertex,view,image:fixed(&row["image"])?,sigma,normal};
        match row["partition"].as_str(){
            Some("fit")=>{fit_views.insert(view);fit.push(o);},
            Some("heldout")=>{held_views.insert(view);heldout.push(o);},
            _=>return Err("E_SCOPE: explicit fit/heldout partition".into()),
        }
    }
    if fit_views.len()<2||held_views.is_empty()||!fit_views.is_disjoint(&held_views){return Err("E_SCOPE: disjoint camera partitions with multiview fitting".into());}
    let rank=request.get("minimumLocalRankDeterminant").map(positive).transpose()?.unwrap_or(1e-9);
    if rank>1./27.{return Err("E_TYPE: normalized local projection rank bound exceeds its attainable range".into());}
    let mut contact_guard=domains.map(|ids|contact::Guard::new(&original,&faces,ids,budget,cancel)).transpose()?;
    let mut p=original.clone();
    let seed=triangulated_seed(&original,&fit,&cameras,&edges,&faces,&protected,&groups,&mut p,&policy,rank,budget,cancel)?;
    let mut steps=0usize;let mut g=vec![[0.;3];n];let mut h=vec![[[0.;3];3];n];let mut delta=g.clone();
    let mut normal_iterations=0usize;let mut normal_fallbacks=0usize;let mut normal_nonconverged=0usize;
    let mut diagonal_blocks=0usize;let mut last_normal_residual=None;
    let mode=bundle(request,&cameras,cam,&fit_views,&held_views,budget,cancel)?;
    if contact_guard.is_some()&&mode.is_some(){return Err("E_SCOPE: ordinary contact correction retains the acquired camera gauge".into());}
    let seed_cameras=if mode.is_some(){cameras.clone()}else{Vec::new()};
    let mut changed_cameras=BTreeSet::new();let mut bundle_changes=0usize;let mut bundle_sweeps=0usize;
    let mut stop="iteration-limit";
    let mut contact_proof=Value::Null;let mut initial_contact=Value::Null;
    let mut correction_rounds=0usize;let mut corrected_vertices=0usize;let mut warm_start_vertices=0usize;let mut resets=0usize;
    loop{
    stop="iteration-limit";
    budget.with_live_scope(|budget|->Result<()>{
    let reduction=coupled::Reduction::new(&protected,&groups,budget,cancel)?;
    for _ in 0..policy.iterations{
        let mut changed=false;
        if let Some(mode)=&mode{
            if bundle_sweeps<mode.sweeps{
                bundle_sweeps+=1;
                let updates=bundle_step(&p,&original,&fit,&mut cameras,&seed_cameras,&edges,&policy,mode,
                    &mut changed_cameras,budget,cancel)?;
                bundle_changes=bundle_changes.checked_add(updates).ok_or("E_LIMIT: accepted camera update count")?;
                changed=updates>0;
            }
        }
        g.fill([0.;3]);h.fill([[0.;3];3]);
        let Some((energy,_,_))=evaluation(&p,&original,&fit,&cameras,&edges,&policy,Some((&mut g,&mut h)),budget,cancel)? else{
            return Err("E_GEOMETRY: starting fit cannot project actual observations".into());};
        let normal=coupled::solve(&g,&h,&edges,&reduction,&policy,&mut delta,budget,cancel)?;
        if normal.gradient<=policy.gradient{if changed{continue;}stop="gradient-tolerance";break;}
        normal_iterations=normal_iterations.checked_add(normal.iterations).ok_or("E_LIMIT: actual normal solve iterations")?;
        normal_fallbacks=normal_fallbacks.checked_add(if normal.fallback{1}else{0}).ok_or("E_LIMIT: surface fallback count")?;
        normal_nonconverged=normal_nonconverged.checked_add(if normal.converged{0}else{1}).ok_or("E_LIMIT: unconverged surface normal solves")?;
        diagonal_blocks=diagonal_blocks.checked_add(normal.diagonal_blocks).ok_or("E_LIMIT: surface preconditioner fallback count")?;
        last_normal_residual=Some(normal.relative_residual);
        let mut scale=1f64;
        for v in &delta{budget.charge(3,cancel)?;let l=length(*v);if !l.is_finite(){return Err("E_NUMERIC: inverse fit direction".into());}
            if l>policy.step{scale=scale.min(policy.step/l);}}
        let mut advanced=false;
        for _ in 0..policy.backtracking{
            budget.charge((n as u64).saturating_mul(8),cancel)?;
            let trial:Vec<_>=p.iter().zip(&delta).map(|(x,v)|add(*x,mul(*v,scale))).collect();
            if valid(&trial,&original,&faces,&policy,budget,cancel)?{
                if let Some((next,_,_))=evaluation(&trial,&original,&fit,&cameras,&edges,&policy,None,budget,cancel)?{
                    if next<energy{p=trial;steps+=1;advanced=true;break;}
                }
            }
            scale*=0.5;
        }
        if !advanced&&!changed{stop="constrained-stationary";break;}
    }
    Ok(())
    })?;
    let Some(guard)=&mut contact_guard else{break;};
    let delta=guard.check(&p,budget,cancel)?;
    if initial_contact.is_null(){initial_contact=delta.clone();}
    let stable=delta["sameExactFaceContactIncidence"]==true;
    if stable{
        contact_proof=json!({"schema":"e03.contact-directed-shape-correction/1","initialDelta":initial_contact,"finalDelta":delta,
            "correctionRounds":correction_rounds,"newlyProtectedVertices":corrected_vertices,"retainedWarmStartVertexSamples":warm_start_vertices,
            "wholeShapeWarmStartResets":resets,"originalBvhBuilds":1,"candidateBvhBuilds":1,"candidateBvhRefits":guard.scans(),
            "triangulatedInitializationRuns":1,"heldoutUsedForCorrection":false,"actualOriginalGeometryRetained":true});
        break;
    }
    // Evidence directs only the affected actual face vertices. Preserve
    // existing seam equality and every authored protection. Every retry
    // protects at least one additional vertex; actual work/memory grants
    // bound remaining optimization, not an arbitrary number of repairs.
    let before=protected.iter().filter(|v|**v).count();
    for (i,freeze) in guard.freeze().iter().enumerate(){if *freeze{protected[i]=true;}}
    for seam in &groups{if seam.iter().any(|&i|protected[i]){for &i in seam{protected[i]=true;}}}
    let after=protected.iter().filter(|v|**v).count();
    if after==before||after==n{
        return Ok(json!({"state":"unresolved","reason":"contact-directed-correction-has-no-remaining-free-geometry","canonicalWrite":false,
            "contactCorrection":{"initialDelta":initial_contact,"finalDelta":delta,"correctionRounds":correction_rounds,
            "newlyProtectedVertices":corrected_vertices+after-before,"heldoutUsedForCorrection":false,"heldoutNotEvaluated":true}}));
    }
    correction_rounds=correction_rounds.checked_add(1).ok_or("E_LIMIT: actual contact repair rounds")?;
    corrected_vertices=corrected_vertices.checked_add(after-before).ok_or("E_LIMIT: actual contact repair vertex count")?;
    for (i,fixed) in protected.iter().enumerate(){if *fixed{p[i]=original[i];}}
    // Keep an already solved unaffected part when it is still geometrically
    // valid after restoring the implicated original face vertices.
    if !valid(&p,&original,&faces,&policy,budget,cancel)?||
        evaluation(&p,&original,&fit,&cameras,&edges,&policy,None,budget,cancel)?.is_none(){
        p.clone_from(&original);resets=resets.checked_add(1).ok_or("E_LIMIT: actual contact warm start resets")?;
    }else{
        warm_start_vertices=warm_start_vertices.checked_add(p.iter().zip(&original).filter(|(a,z)|a!=z).count()).ok_or("E_LIMIT: retained actual warm-start positions")?;
    }
    }
    // The independently checked contact geometry is now frozen; release
    // both exact BVHs before independent heldout evaluation and material
    // frame transport, keeping their actual resident cost disjoint.
    if let Some(guard)=contact_guard.take(){guard.release(budget);}
    let (_,fit_rms,fit_max)=evaluation(&p,&original,&fit,&cameras,&edges,&policy,None,budget,cancel)?.ok_or("E_GEOMETRY: invalid final fit projection")?;
    let (_,held_rms,held_max)=evaluation(&p,&original,&heldout,&cameras,&[],&policy,None,budget,cancel)?.ok_or("E_GEOMETRY: invalid held-out projection")?;
    if fit_rms>policy.fit_rms||held_rms>policy.held_rms{
        let mut unresolved=witness("independent reprojection tolerance not satisfied",fit_rms,held_rms,steps);
        unresolved["multiviewInitialization"]=seed;if !contact_proof.is_null(){unresolved["contactCorrection"]=contact_proof;}return Ok(unresolved);
    }
    let fit_vertex=request.get("maximumLocalFitErrorSigma").map(positive).transpose()?.unwrap_or(policy.fit_rms);
    let held_vertex=request.get("maximumLocalHeldoutErrorSigma").map(positive).transpose()?.unwrap_or(policy.held_rms);
    let vertex_support=local_support(&p,&fit,&heldout,&cameras,policy.depth,rank,fit_vertex,held_vertex,budget,cancel)?;
    let mut component_support=Vec::new();
    for component in components{
        let id=component["id"].as_str().ok_or("E_TYPE: actual support component identity")?;
        let (offset,count)=offsets[id];budget.charge(u64::try_from(count)?,cancel)?;
        let actual=&vertex_support[offset..offset+count];
        let supported=actual.iter().filter(|row|row["state"]=="heldout-point-supported").count();
        let mut rows=Vec::new();rows.try_reserve_exact(count)?;
        for (index,row) in actual.iter().enumerate(){let mut row=row.clone();row["vertex"]=json!(index);rows.push(row);}
        component_support.push(json!({"component":id,"supportedVertices":supported,"vertexCount":count,
            "unresolvedVertices":count-supported,"vertices":rows}));
    }
    let shading=shading_frames(&original,&p,&faces,&edges,policy.area,budget,cancel)?;
    let mut result=asset.clone();
    let mut authored_normals=0usize;let mut carried_tangents=0usize;let mut unresolved_tangents=0usize;
    for c in result["components"].as_array_mut().ok_or("E_TYPE: mutable components")?{
        let (offset,n)=offsets[c["id"].as_str().ok_or("E_TYPE: component identity")?];
        // A protected independent morph basis whose base positions
        // stayed exact needs no shading transport; preserve its actual
        // authored normals/tangents and coefficient basis verbatim.
        if c.get("morphTargets").or_else(||c.get("morph_targets")).and_then(Value::as_array).is_some_and(|v|!v.is_empty())&&
            p[offset..offset+n]==original[offset..offset+n]{continue;}
        c["vertices"]=json!(&p[offset..offset+n]);
        let (authored,carried,unresolved)=shading.transport(c,offset,n,budget,cancel)?;
        authored_normals+=authored;carried_tangents+=carried;unresolved_tangents+=unresolved;
    }
    let effective=if changed_cameras.is_empty(){Value::Null}else{
        let source_size=crate::native_program::value_bytes(camera_values,budget.max_bytes.saturating_sub(budget.live_bytes),0)?;
        budget.reserve(source_size.checked_add(u64::try_from(changed_cameras.len())?.checked_mul(4096)
            .ok_or("E_LIMIT: retained refined camera receipts")?).ok_or("E_LIMIT: retained camera output and exact source rows")?)?;
        Value::Array(cam.iter().enumerate().map(|(index,declared)|{
            if !changed_cameras.contains(&index){return declared.clone();}
            let mut updated=declared.clone();updated["matrix"]=json!(cameras[index]);updated["previousCalibratedProposalMatrix"]=declared["matrix"].clone();
            updated["origin"]=json!("joint-geometry-camera-fit");updated["individualCameraHeldoutWasForInitialProposal"]=json!(true);
            updated["calibrationEstablished"]=json!(false);updated
        }).collect())
    };
    let bundle_replay=mode.as_ref().map(|scope|json!({"state":if bundle_changes==0{"retained-initial-fit-camera-proposals"}else{"bounded-alternating-camera-surface-fit"},
        "sweeps":bundle_sweeps,"acceptedCameraUpdates":bundle_changes,"refinedViews":changed_cameras,
        "fixedMetricGaugeViews":scope.locked,"heldoutCameraViews":held_views,"heldoutDatapointsUsedForRefinement":false,
        "maximumSeedCameraDriftPixels":scope.maximum_drift,"globalOptimalityClaimed":false})).unwrap_or_else(||
            json!({"state":"not-enrolled-or-insufficient-fixed-camera-gauge","heldoutDatapointsUsedForRefinement":false}));
    let mut output=json!({"state":"fitted","asset":result,"pointSupport":component_support,
        "effectiveCameras":effective,"bundleAdjustment":bundle_replay,"multiviewInitialization":seed,
        "shadingTransport":{"method":"actual fitted local surface normal and incident-edge tangent twist",
            "tangentTwistSupportedVertices":shading.supported,"transportedAuthoredNormals":authored_normals,
            "transportedAuthoredTangents":carried_tangents,"unresolvedPreviousTangents":unresolved_tangents,
            "materialAssignmentsAndUvUnchanged":true,"independentAppearanceVerified":false},
        "pointSupportScope":"calibrated fitting and heldout ray geometry; unobserved topology is not established","fitRmsSigma":fit_rms,"heldoutRmsSigma":held_rms,"fitMaximumSigma":fit_max,"heldoutMaximumSigma":held_max,
        "acceptedIterations":steps,"termination":stop,"fitViews":fit_views,"heldoutViews":held_views,"fitObservations":fit.len(),"heldoutObservations":heldout.len(),
        "coupledFit":{"method":"matrix-free robust Gauss-Newton on constrained displacement groups","actualNormalIterations":normal_iterations,
            "nonconvergedNormalSolves":normal_nonconverged,"preconditionedGradientFallbacks":normal_fallbacks,
            "diagonalPreconditionerBlocks":diagonal_blocks,"lastActualRelativeNormalResidual":last_normal_residual,
            "heldoutUsedForFitting":false,"globalOptimalityClaimed":false},
        "topologyChanged":false,"skinWeightsChanged":false,"canonicalWrite":false,"epistemic":"constrained-image-derived-candidate",
        "visibilityEstablished":false,"globalOptimalityEstablished":false,"selfIntersectionEstablished":false});
    if !contact_proof.is_null(){output["contactCorrection"]=contact_proof;}
    Ok(output)
}


#[cfg(test)]
mod local_geometric_support{
    use super::*;
    #[test]
    fn one_good_average_cannot_hide_a_point_without_independent_ray_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let point=[1.,2.,3.];
        let cameras=[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,0.,1.]],
            [[1.,0.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]],
            [[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]];
        let witness=|vertex,view,image|Observation{vertex,view,image,sigma:[1.,1.],normal:None};
        let fit=[witness(0,0,[1.,2.]),witness(0,1,[1.,3.]),
            witness(1,0,[1.,2.]),witness(1,1,[1.,3.]),witness(2,0,[1.,2.])];
        let held=[witness(0,2,[2.,3.]),witness(1,2,[12.,3.]),witness(2,2,[2.,3.])];
        let output=local_support(&[point;4],&fit,&held,&cameras,0.01,1e-9,1.,1.,&mut b,&c).unwrap();
        assert_eq!(output[0]["state"],"heldout-point-supported");
        assert_eq!(output[1]["state"],"heldout-point-disagrees");
        assert_eq!(output[2]["state"],"rank-deficient");
        assert_eq!(output[3]["state"],"unobserved");
    }
}

#[cfg(test)]
mod future_joint_camera_fixture{
    use super::*;
    #[test]
    fn actual_projective_update_uses_only_fit_points_and_keeps_fixed_geometry_gauge(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let source=[
            [0.,0.,2.],[1.,0.,2.2],[0.,1.,2.4],[1.,1.,2.6],[0.2,0.1,3.8],[0.8,0.4,4.],
            [0.2,0.7,4.2],[0.7,0.8,4.4],[0.4,0.2,5.],[0.6,0.5,5.2],[0.5,0.9,5.4],[0.9,0.2,5.5]
        ];
        let base=[[100.,0.,10.,0.],[0.,100.,8.,0.],[0.,0.,1.,0.]];
        let correct=[[100.,0.,10.,-35.],[0.,100.,8.,0.],[0.,0.,1.,0.]];
        let original=[[100.,0.,10.,-33.],[0.,100.,8.,0.],[0.,0.,1.,0.]];
        let other=[[100.,0.,10.,18.],[0.,100.,8.,0.],[0.,0.,1.,0.]];
        let truth=[base,correct,other,base];let mut actual=[base,original,other,base];
        let descriptors=json!([{"origin":"explicit-source-calibration"},{"model":"perspective"},
            {"origin":"explicit-source-calibration"},{"origin":"explicit-source-calibration"}]);
        let config=json!({"bundleAdjustment":{"schema":"asterion.native-locked-gauge-bundle-fit/1","maximumSweeps":1,
            "maximumAnchorsPerCamera":12,"minimumFixedCameraBaselineMetres":0.1,"minimumRobustImprovement":0.001,
            "maximumUpdatePixels":10.0,"cameraPolicy":{"minimumFitAnchors":6,"minimumDepth":0.001,
                "eigenSweeps":120,"eigenTolerance":1.0e-12,"rankTolerance":1.0e-10,"iterations":8,"huberSigma":2.0}}});
        let mut fit=Vec::new();
        for view in 0..3{for (vertex,point) in source.iter().copied().enumerate(){
            fit.push(Observation{vertex,view,image:project(point,&truth[view],0.01).unwrap().0,sigma:[1.,1.],normal:None});
        }}
        let policy=Policy{iterations:1,backtracking:2,regularization:0.1,prior:0.1,huber:2.,depth:0.01,
            area:1.0e-12,step:0.1,displacement:0.1,gradient:1.0e-6,fit_rms:1.,held_rms:1.};
        let modes=bundle(&config,&actual,descriptors.as_array().unwrap(),&BTreeSet::from([0,1,2]),&BTreeSet::from([3]),&mut b,&c).unwrap().unwrap();
        let initial=actual;
        let mut changed=BTreeSet::new();
        assert_eq!(bundle_step(&source,&source,&fit,&mut actual,&initial,&[],&policy,&modes,&mut changed,&mut b,&c).unwrap(),1);
        assert_eq!(changed,BTreeSet::from([1]));
        for fixed in [0,2,3]{assert_eq!(initial[fixed],actual[fixed]);}
        for point in source{
            let prior=project(point,&correct,0.01).unwrap().0;let revised=project(point,&actual[1],0.01).unwrap().0;
            assert!((prior[0]-revised[0]).hypot(prior[1]-revised[1])<1.0e-5);
        }
    }
}

#[cfg(test)]
mod coupled_fit_regression{
    use super::*;
    #[test]
    fn actual_fitted_edge_rotation_transports_authored_normal_and_tangent_frames(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let original=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[1.,1.,0.]];
        // Independent expected 3D rotation: 60 degrees around Z, followed
        // by 30 degrees around X. A normal-only method loses the first
        // twist, while stale tangents fail the transported material basis.
        let rotate=|[x,y,z]:V3|{let a=0.5*x-3f64.sqrt()/2.*y;let d=3f64.sqrt()/2.*x+0.5*y;
            [a,3f64.sqrt()/2.*d-0.5*z,0.5*d+3f64.sqrt()/2.*z]};
        let p=original.map(rotate);
        let faces=[[0,1,2],[2,1,3]].map(|vertices|Face{vertices,normal:normal(&original,vertices)});
        let edges=[[0,1],[0,2],[1,2],[1,3],[2,3]];
        let shading=shading_frames(&original,&p,&faces,&edges,1e-10,&mut b,&cancel).unwrap();
        let authored=normalized([0.2,0.3,1.]).unwrap();
        let tangent=normalized([authored[2],0.,-authored[0]]).unwrap();
        let mut part=json!({"normals":vec![authored;4],"tangents":vec![[tangent[0],tangent[1],tangent[2],-1.];4],
            "uv":[[0,0],[1,0],[0,1],[1,1]],"joint_indices":[[0],[0],[0],[0]],"weights":[[1],[1],[1],[1]]});
        let original_attributes=part.clone();
        let receipt=shading.transport(&mut part,0,4,&mut b,&cancel).unwrap();
        assert_eq!(receipt,(4,4,0));assert_eq!(shading.supported,4);
        for i in 0..4{
            let n=fixed::<3>(&part["normals"][i]).unwrap();let [x,y,z,w]=fixed::<4>(&part["tangents"][i]).unwrap();
            let t=[x,y,z];assert!(length(sub(n,rotate(authored)))<1e-10);
            assert!(length(sub(t,rotate(tangent)))<1e-10);assert!(dot(n,t).abs()<1e-10);assert_eq!(w,-1.);
        }
        for field in ["uv","joint_indices","weights"]{assert_eq!(part[field],original_attributes[field]);}
    }
    #[test]
    fn unseen_interior_surface_follows_rank_supported_neighbour_frame_before_nonlinear_fit(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let base=[[0.,0.,2.],[1.,0.,2.],[0.,1.,2.],[-1.,0.,2.],[0.,-1.,2.]];
        let (sin,cos)=0.3f64.sin_cos();
        let truth=base.map(|[x,y,z]|[cos*x-sin*y+0.2,sin*x+cos*y+0.12,z+0.08]);
        let cameras:[Camera;3]=[
            [[100.,0.,30.,0.],[0.,100.,30.,0.],[0.,0.,1.,0.]],
            [[100.,0.,30.,-30.],[0.,100.,30.,0.],[0.,0.,1.,0.]],
            [[100.,0.,30.,0.],[0.,100.,30.,20.],[0.,0.,1.,0.]]
        ];
        let policy=Policy{iterations:8,backtracking:12,regularization:0.01,prior:0.0001,huber:2.,depth:0.01,
            area:1e-10,step:1.,displacement:1.,gradient:1e-8,fit_rms:0.1,held_rms:0.1};
        let faces=[[0,1,2],[0,2,3],[0,3,4],[0,4,1]].map(|vertices|Face{vertices,normal:normal(&base,vertices)});
        let edges=[[0,1],[0,2],[0,3],[0,4],[1,2],[2,3],[3,4],[4,1]];
        let mut fit=Vec::new();
        // The middle vertex has no fit observation in either camera.
        for(view,camera)in cameras[..2].iter().enumerate(){for vertex in 1..5{
            fit.push(Observation{vertex,view,image:project(truth[vertex],camera,0.01).unwrap().0,sigma:[0.02,0.02],normal:None});
        }}
        let independent=[Observation{vertex:0,view:2,image:project(truth[0],&cameras[2],0.01).unwrap().0,sigma:[0.02,0.02],normal:None}];
        let before=evaluation(&base,&base,&independent,&cameras,&[],&policy,None,&mut b,&cancel).unwrap().unwrap().1;
        let mut points=base.to_vec();
        let receipt=triangulated_seed(&base,&fit,&cameras,&edges,&faces,&[false;5],&[],&mut points,&policy,1e-9,&mut b,&cancel).unwrap();
        assert_eq!(receipt["rankSupportedGroups"],4);
        assert_eq!(receipt["acceptedTopologyNeighbourGroups"],1);
        assert_eq!(receipt["heldoutUsedForInitialization"],false);
        for (&point,&expected) in points.iter().zip(&truth){assert!(length(sub(point,expected))<1e-8);}
        let after=evaluation(&points,&base,&independent,&cameras,&[],&policy,None,&mut b,&cancel).unwrap().unwrap().1;
        assert!(after<before*1e-6);
        // Conflicting deformation of an additional anchor must not produce
        // a rigid extrapolation with fabricated authority.
        let mut inconsistency=(1..5).map(|i|(base[i],truth[i])).collect::<Vec<_>>();
        inconsistency[3].1[1]+=1.;
        assert!(rigid_neighbour_prediction(base[0],&inconsistency,&mut b,&cancel).unwrap().is_none());
    }
    #[test]
    fn fitting_only_metric_seed_reconstructs_actual_vertices_and_preserves_a_split_chart(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let base=[[0.,0.,2.],[1.,0.,2.],[0.,1.,2.],[1.,0.,2.],[0.,1.,2.],[1.,1.,2.]];
        let truth=[base[0],[1.2,0.12,2.1],[-0.06,1.1,2.15],[1.2,0.12,2.1],[-0.06,1.1,2.15],[1.14,1.08,2.2]];
        let cameras:[Camera;3]=[
            [[100.,0.,30.,0.],[0.,100.,30.,0.],[0.,0.,1.,0.]],
            [[100.,0.,30.,-30.],[0.,100.,30.,0.],[0.,0.,1.,0.]],
            [[100.,0.,30.,0.],[0.,100.,30.,20.],[0.,0.,1.,0.]]
        ];
        let policy=Policy{iterations:8,backtracking:12,regularization:0.001,prior:0.001,huber:2.,depth:0.01,
            area:1e-10,step:1.,displacement:1.,gradient:1e-8,fit_rms:0.1,held_rms:0.1};
        let faces=[[0,1,2],[4,3,5]].map(|vertices|Face{vertices,normal:normal(&base,vertices)});
        let edges=[[0,1],[0,2],[1,2],[3,4],[3,5],[4,5]];
        let mut fit=Vec::new();let mut independent=Vec::new();
        for (i,camera) in cameras.iter().enumerate(){for (vertex,&point) in truth.iter().enumerate(){
            let o=Observation{vertex,view:i,image:project(point,camera,0.01).unwrap().0,sigma:[0.02,0.02],normal:None};
            if i<2{fit.push(o);}else{independent.push(o);}
        }}
        let mut points=base.to_vec();
        let before=evaluation(&points,&base,&independent,&cameras,&[],&policy,None,&mut b,&cancel).unwrap().unwrap().1;
        let receipt=triangulated_seed(&base,&fit,&cameras,&edges,&faces,&[true,false,false,false,false,false],
            &[vec![1,3],vec![2,4]],&mut points,&policy,1e-9,&mut b,&cancel).unwrap();
        assert_eq!(receipt["accepted"],true);assert_eq!(receipt["rankSupportedGroups"],3);
        assert_eq!(receipt["heldoutUsedForInitialization"],false);
        for (&point,&expected) in points.iter().zip(&truth){assert!(length(sub(point,expected))<1e-9);}
        assert_eq!(points[0],base[0]);assert_eq!(points[1],points[3]);assert_eq!(points[2],points[4]);
        let after=evaluation(&points,&base,&independent,&cameras,&[],&policy,None,&mut b,&cancel).unwrap().unwrap().1;
        assert!(after<before*1e-6);
    }
    #[test]
    fn actual_multiview_fit_uses_full_camera_jacobian_and_keeps_holdout_out_of_the_solve(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<27,1<<29);
        let base=[[0.,0.,2.],[1.,0.,2.],[0.,1.,2.],[1.,1.,2.]];
        let truth=[base[0],[1.08,-0.025,2.035],[0.02,1.055,1.97],[1.07,1.04,2.05]];
        let cameras:[Camera;3]=[
            [[1.,0.4,0.2,0.],[0.2,1.,-0.1,0.],[0.,0.,0.,1.]],
            [[0.35,0.1,1.,0.],[0.8,-0.4,0.35,0.],[0.,0.,0.,1.]],
            [[0.6,0.2,-0.3,0.],[0.1,0.7,0.5,0.],[0.,0.,0.,1.]]
        ];
        let camera_values=json!((0..3).map(|i|json!({"source":i,"matrix":cameras[i],"origin":"explicit-source-calibration"})).collect::<Vec<_>>());
        let sources=json!((0..3).map(|i|json!({"handle":i,"sha256":format!("{:064x}",i+1)})).collect::<Vec<_>>());
        let asset=json!({"components":[{"id":"body","vertices":base,"triangles":[[0,1,2],[2,1,3]],"uvs":[[0,0],[1,0],[0,1],[1,1]],"weights":[]}]});
        let mut observations=Vec::new();
        for (i,camera) in cameras.iter().enumerate(){for (j,&point) in truth.iter().enumerate(){
            observations.push(json!({"component":"body","vertex":j,"view":i,"image":project(point,camera,0.01).unwrap().0,
                "sigma":[0.01,0.01],"partition":if i<2{"fit"}else{"heldout"}}));
        }}
        let mut request=json!({"iterations":32,"backtracking":12,"edgeWeight":0.001,"priorWeight":0.001,"huberSigma":2.,
            "minimumDepth":0.01,"minimumDoubleArea":1e-10,"maximumStep":0.1,"maximumDisplacement":0.5,"gradientTolerance":1e-8,
            "maximumFitRmsSigma":0.2,"maximumHeldoutRmsSigma":0.2,"protected":[{"component":"body","vertex":0}],
            "seams":[],"observations":observations});
        let first=fit(&asset,&camera_values,&sources,&request,&mut budget,&cancel).unwrap();
        assert_eq!(first["state"],"fitted");
        let p=first["asset"]["components"][0]["vertices"].as_array().unwrap();
        for (row,target) in p.iter().zip(truth){assert!(length(sub(fixed(row).unwrap(),target))<1e-4);}
        assert_eq!(first["asset"]["components"][0]["vertices"][0],json!(base[0]));
        assert_eq!(first["asset"]["components"][0]["uvs"],asset["components"][0]["uvs"]);
        assert_eq!(first["coupledFit"]["heldoutUsedForFitting"],false);
        assert!(first["coupledFit"]["actualNormalIterations"].as_u64().unwrap()>0);
        for row in request["observations"].as_array_mut().unwrap().iter_mut().filter(|v|v["partition"]=="heldout"){
            row["image"][0]=json!(row["image"][0].as_f64().unwrap()+0.0001);
        }
        let second=fit(&asset,&camera_values,&sources,&request,&mut Budget::new(1<<27,1<<29),&cancel).unwrap();
        assert_eq!(second["state"],"fitted");
        assert_eq!(second["asset"],first["asset"]);
        for row in request["observations"].as_array_mut().unwrap().iter_mut().filter(|v|v["partition"]=="heldout"){
            row["image"][0]=json!(row["image"][0].as_f64().unwrap()+10.);
        }
        let rejected=fit(&asset,&camera_values,&sources,&request,&mut Budget::new(1<<27,1<<29),&cancel).unwrap();
        assert_eq!(rejected["state"],"unresolved");assert!(rejected["asset"].is_null());
    }
}

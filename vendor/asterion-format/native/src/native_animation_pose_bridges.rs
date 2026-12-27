//! Offline screen-space continuation of a temporarily unsupported articulated
//! point. Only actual bracketing source observations and a continuously
//! observed parent trajectory may establish an internal hint. These are
//! not observed joint positions, independent motion capture or metric depth.
use super::*;
type P2=[f64;2];
type Trace=Vec<Option<P2>>;
pub(super) struct Bridges{pub traces:Vec<Option<Trace>>,pub gaps:usize,pub samples:usize}
fn relative(a:P2,z:P2)->P2{[a[0]-z[0],a[1]-z[1]]}
fn curve(a:f64,z:f64,m0:Option<f64>,m1:Option<f64>,span:f64,t:f64)->f64{
    let secant=(z-a)/span;if secant==0.{return a;}
    let ratio=|m:Option<f64>|(m.unwrap_or(secant)/secant).clamp(0.,3.);
    let mut p=ratio(m0);let mut q=ratio(m1);
    // A monotone cubic follows only endpoint-supported signed relative
    // motion; no overshoot or fabricated turn through the hidden interval.
    if p+q>3.{let factor=3./(p+q);p*=factor;q*=factor;}
    let t2=t*t;let t3=t2*t;
    ((2.*t3-3.*t2+1.)*a+(t3-2.*t2+t)*span*p*secant+
        (-2.*t3+3.*t2)*z+(t3-t2)*span*q*secant).clamp(a.min(z),a.max(z))
}
pub(super) fn build(paths:&[Trace],parents:&[Option<usize>],b:&mut Numeric,c:&AtomicBool)->Result<Bridges>{
    let mut result=Bridges{traces:(0..paths.len()).map(|_|None).collect(),gaps:0,samples:0};
    for (joint,path) in paths.iter().enumerate(){
        let Some(parent)=parents[joint]else{continue;};
        let parent=&paths[parent];if parent.len()!=path.len(){return Err("E_SHAPE: exact parent/joint motion clock".into());}
        let estimate=(path.len()as u64).checked_mul(96).ok_or("E_LIMIT: actual occlusion bridge work")?;
        if estimate>b.max_work.saturating_sub(b.work){break;}
        let mut i=0usize;
        while i<path.len(){b.charge(4,c)?;
            if path[i].is_some(){i+=1;continue;}
            let first=i;while i<path.len()&&path[i].is_none(){b.charge(4,c)?;i+=1;}
            if first==0||i==path.len(){continue;}let a=first-1;let z=i;
            b.charge((z-a+1)as u64,c)?;if parent[a..=z].iter().any(Option::is_none){continue;}
            let left=relative(path[a].unwrap(),parent[a].unwrap());let right=relative(path[z].unwrap(),parent[z].unwrap());
            let before=if a>0{path[a-1].zip(parent[a-1]).map(|(p,q)|relative(p,q)).map(|p|relative(left,p))}else{None};
            let after=path.get(z+1).copied().flatten().zip(parent.get(z+1).copied().flatten()).map(|(p,q)|relative(p,q)).map(|p|relative(p,right));
            let span=(z-a)as f64;
            let scratch=(z-first)as u64*std::mem::size_of::<P2>()as u64;
            if scratch>b.max_bytes.saturating_sub(b.live_bytes){continue;}b.reserve(scratch)?;
            let mut values=Vec::new();values.try_reserve_exact(z-first)?;for at in first..z{b.charge(64,c)?;
                let t=(at-a)as f64/span;let p=parent[at].unwrap();
                let point=std::array::from_fn::<_,2,_>(|k|p[k]+curve(left[k],right[k],before.map(|v|v[k]),after.map(|v|v[k]),span,t));
                if point.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){values.clear();break;}
                values.push(point);
            }
            if values.len()!=z-first{b.release(scratch);continue;}
            if result.traces[joint].is_none(){
                let bytes=(path.len()as u64).checked_mul(std::mem::size_of::<Option<P2>>()as u64).ok_or("E_LIMIT: actual retained bridge trace")?;
                if bytes>b.max_bytes.saturating_sub(b.live_bytes){b.release(scratch);break;}
                b.reserve(bytes)?;result.traces[joint]=Some(path.clone());
            }
            let row=result.traces[joint].as_mut().unwrap();
            for (at,value)in (first..z).zip(values){row[at]=Some(value);result.samples+=1;}
            b.release(scratch);result.gaps+=1;
        }
    }Ok(result)
}
#[derive(Default)]pub(super) struct Witness{pub compared:usize,pub accepted:usize,pub deferred:usize,pub hint_before:f64,pub hint_after:f64}
pub(super) fn refine(rig:&Rig,pose:&[Quat],observed:&[Option<Vec3>],hints:&[Option<Vec3>],span:f64,
    camera:Option<&registered::Projection>,travel:Vec3,skin:Option<&skin_quality::SkinQuality>,
    contact:Option<&contact_stage::Stage>,stats:&mut Witness,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<Quat>,f64)>>{
    if !hints.iter().any(Option::is_some){return Ok(None);}
    // Never change an observed point to favour a synthesized one. This
    // optional fit has its own actual work grant, and may be skipped.
    let remaining=b.max_work.saturating_sub(b.work);
    if remaining<(rig.locals.len()as u64).saturating_mul(4096){stats.deferred+=1;return Ok(None);}
    let old_limit=b.max_work;b.max_work=b.work.saturating_add(remaining/5);
    let result=b.with_live_scope(|b|->Result<Option<(Vec<Quat>,f64)>>{
        let bytes=(rig.locals.len()as u64).checked_mul(512).and_then(|v|v.checked_add((rig.joints.len()as u64).saturating_mul(128))).ok_or("E_LIMIT: articulated bridge workspace")?;
        if bytes>b.max_bytes.saturating_sub(b.live_bytes){stats.deferred+=1;return Ok(None);}
        b.reserve(bytes)?;
        let old=rig.world(pose,b,c)?;let before=projected_error(rig,&old,hints,camera,travel);
        if !before.is_finite()||before<=0.{return Ok(None);}
        let combined=observed.iter().zip(hints).map(|(a,z)|(*a).or(*z)).collect::<Vec<_>>();
        let mut descendants=vec![false;rig.joints.len()];
        for i in (0..rig.joints.len()).rev(){if let Some(parent)=rig.joint_parents[i]{
            let blocked=descendants[i]||observed[i].is_some();descendants[parent]|=blocked;
        }}
        // Frozen ancestors of every actual measured point preserve its
        // exact kinematic location. Only a hidden branch's independent
        // rotational degrees of freedom can be guided here.
        let allowed=descendants.iter().enumerate().map(|(i,&observed_descendant)|!observed_descendant&&rig.joint_parents[i].is_some()).collect::<Vec<_>>();
        if !allowed.iter().any(|&v|v){return Ok(None);}
        let (trial,_,_)=solve_with_mask(rig,pose,&combined,span,camera,travel,Some(&allowed),b,c)?;
        let new=rig.world(&trial,b,c)?;let after=projected_error(rig,&new,hints,camera,travel);
        stats.compared+=1;
        if !after.is_finite()||after>=before{return Ok(None);}
        let mut actual=0.;
        for (&node,target) in rig.joints.iter().zip(observed){b.charge(96,c)?;
            let Some(target)=target else{continue;};
            let Some((a,_))=residual(origin(old[node]),*target,camera,travel)else{return Ok(None);};
            let Some((z,_))=residual(origin(new[node]),*target,camera,travel)else{return Ok(None);};
            // Arithmetic uncertainty only, not a pose-quality allowance.
            if z>a+f64::EPSILON*64.*(a.abs()+z.abs()).max(1.){return Ok(None);}actual+=z;
        }
        if let Some(skin)=skin{if !skin.nonworse(rig,pose,rig,&trial,b,c)?{return Ok(None);}}
        if let Some(stage)=contact{if !stage.nonworse(rig,pose,&trial,b,c)?{return Ok(None);}}
        stats.accepted+=1;stats.hint_before+=before;stats.hint_after+=after;Ok(Some((trial,actual)))
    });
    b.max_work=old_limit;
    match result{Err(e)if ["E_BUDGET","E_RESOURCE","E_LIMIT","E_GEOMETRY: degenerate"].iter().any(|code|e.to_string().contains(code))=>{stats.deferred+=1;Ok(None)},r=>r}
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn hidden_articulation_advances_actual_portable_pose_without_moving_observed_ancestor()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<30);
        let local=|translation|Local{translation,rotation:QID,scale:[1.;3]};
        let link=reconstruct([1.,0.,0.],QID,[1.;3]);
        let rig=Rig{scene:0,order:vec![0,1,2],parents:vec![None,Some(0),Some(1)],locals:vec![identity(),link,link],
            animated:vec![Some(local(ZERO)),Some(local([1.,0.,0.])),Some(local([1.,0.,0.]))],
            joints:vec![0,1,2],joint_index:vec![Some(0),Some(1),Some(2)],joint_parents:vec![None,Some(0),Some(1)],
            rest:vec![identity(),link,mul(link,link)],bind_error:0.};
        let observed=[Some(ZERO),Some([1.,0.,0.]),None];let hints=[None,None,Some([1.,1.,0.])];
        let initial=[QID;3];let before=rig.world(&initial,&mut b,&c)?;let mut stats=Witness::default();
        let (pose,error)=refine(&rig,&initial,&observed,&hints,2.,None,ZERO,None,None,&mut stats,&mut b,&c)?.expect("hidden branch rotation");
        let after=rig.world(&pose,&mut b,&c)?;
        assert_eq!(origin(before[0]),origin(after[0]));assert_eq!(origin(before[1]),origin(after[1]));assert_eq!(error,0.);
        assert_ne!(pose[1],QID);assert_eq!(pose[0],QID);assert!(stats.hint_after<stats.hint_before);assert_eq!(stats.accepted,1);
        assert!((norm(sub(origin(after[2]),origin(after[1])))-1.).abs()<1e-12);
        Ok(())
    }
    #[test]fn hidden_child_follows_actual_parent_and_bounded_relative_return_without_rewriting_measurements()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<22,1<<24);
        let root=(0..7).map(|i|Some([0.1+0.05*i as f64,0.2])).collect::<Vec<_>>();
        let child=vec![Some([0.25,0.2]),Some([0.32,0.2]),None,None,None,Some([0.65,0.3]),Some([0.71,0.32])];
        let unsupported=vec![None;7];let paths=vec![root.clone(),child.clone(),unsupported];
        let hints=build(&paths,&[None,Some(0),Some(0)],&mut b,&c)?;
        assert_eq!(hints.gaps,1);assert_eq!(hints.samples,3);assert!(hints.traces[0].is_none()&&hints.traces[2].is_none());
        let bridge=hints.traces[1].as_ref().unwrap();for i in [0,1,5,6]{assert_eq!(bridge[i],child[i]);}
        for i in 2..5{let p=bridge[i].unwrap();let r=root[i].unwrap();assert!((0.17..=0.30).contains(&(p[0]-r[0])));assert!((0.2..=0.3).contains(&p[1]));}
        let mut missing_parent=paths.clone();missing_parent[0][3]=None;
        assert!(build(&missing_parent,&[None,Some(0),Some(0)],&mut b,&c)?.traces[1].is_none());Ok(())
    }
}

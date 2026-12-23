//! Proper pose proposals from original depth without a camera-pose prior.
//! Find descriptor pairs in a local metric frame, then enumerate their
//! two-point, oriented-normal bases. A camera-check original is not an input.
use super::*;
use crate::owned_character_completion::fit_original_metric_seed;

pub(super) fn principal(center:Point,normal:Point,tangent:Point,points:[Point;8],p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<[f64;2]>>{
    b.charge(896,c)?;
    let projected=sub(tangent,scale(normal,dot(normal,tangent)));
    let norm_t=norm(projected);
    if !norm_t.is_finite()||norm_t<=0.{return Ok(None);}
    let u=scale(projected,1./norm_t);let v=cross(normal,u);
    let delta=points.map(|point|sub(point,center));
    let radius=delta.iter().map(|&d|norm(d)).fold(0.,f64::max);
    if !radius.is_finite()||radius<=0.{return Ok(None);}
    // The local height Hessian is represented in an arbitrary metric tangent
    // basis. Its two signed principal curvatures do not encode camera roll.
    let mut matrix=[[0.;3];3];let mut rhs=[0.;3];
    for d in delta{
        let d=scale(d,1./radius);
        let x=dot(d,u);let y=dot(d,v);
        let a=[0.5*x*x,x*y,0.5*y*y];
        for i in 0..3{
            rhs[i]+=a[i]*dot(d,normal);
            for j in 0..3{matrix[i][j]+=a[i]*a[j];}
        }
    }
    let Ok(solved)=inverse(matrix,p)else{return Ok(None);};
    let [a,h,z]=scale(mul(solved,rhs),1./radius);
    let center=(a+z)*0.5;let spread=((a-z)*0.5).hypot(h);
    let principal=[center-spread,center+spread];
    Ok(principal.iter().all(|v|v.is_finite()).then_some(principal))
}

pub(super) struct Search{comparisons:usize,hypotheses:usize,base:f64,length:f64,normal:f64,sine:f64}
impl Search{
    pub(super) fn read(spec:&Value)->Result<Self>{
        if spec.as_object().map_or(0,|v|v.len())!=6{return Err("E_SCOPE: exact signed prior-free metric search".into());}
        let result=Self{comparisons:count(&spec["maximumInvariantComparisons"])?,hypotheses:count(&spec["maximumPoseHypotheses"])?,
            base:positive(&spec["minimumBasisLengthMetres"])?,length:positive(&spec["maximumBasisLengthErrorMetres"])?,
            normal:positive(&spec["maximumBasisNormalInvariantError"])?,sine:positive(&spec["minimumBasisNormalSine"])?};
        if !(6..=33_554_432).contains(&result.comparisons)||!(1..=65_536).contains(&result.hypotheses)||
            result.base>2.||result.length>0.2||result.length>=result.base||result.normal>0.5||result.sine>=1.{
            return Err("E_SCOPE: prior-free metric correspondence and oriented basis work bounds".into());
        }
        Ok(result)
    }
}
#[derive(Clone,Copy)]
struct Pair{from:usize,to:usize,error:f64}
#[derive(Clone,Copy)]
struct Basis{point:Point,x:Point,y:Point,z:Point,length:f64,angles:Point}
impl Basis{
    fn reversed(self)->Self{
        Self{x:scale(self.x,-1.),y:scale(self.y,-1.),angles:[-self.angles[1],-self.angles[0],self.angles[2]],..self}
    }
}
struct IndexedBasis{features:[usize;2],observed:Basis}

fn comparison_used(count:&mut usize,max:usize)->Result<()>{
    if *count>=max{
        return Err("E_LIMIT: signed invariant search excludes possible original bases; pose remains unresolved".into());
    }
    *count+=1;
    Ok(())
}
fn observed_index(world:&Bank,needed:&[bool],s:&Search,spent:&mut usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Vec<IndexedBasis>>{
    let mut index=Vec::new();
    for (i,&needed_i) in needed.iter().enumerate(){
        if !needed_i{continue;}
        for (j,&needed_j) in needed.iter().enumerate().skip(i+1){
            b.charge(16,c)?;
            if !needed_j{continue;}
            comparison_used(spent,s.comparisons)?;
            b.charge(112,c)?;
            if let Some(observed)=basis(world.features[i],world.features[j],s){
                b.reserve(320)?;index.push(IndexedBasis{features:[i,j],observed});
            }
        }
    }
    let n=u64::try_from(index.len())?;
    b.charge(n.checked_mul(u64::from(n.checked_ilog2().unwrap_or(0)+1)*96)
        .ok_or("E_LIMIT: sortable original metric basis index")?,c)?;
    index.sort_unstable_by(|a,z|a.observed.length.total_cmp(&z.observed.length).then(a.features.cmp(&z.features)));
    Ok(index)
}

fn basis(a:Feature,z:Feature,s:&Search)->Option<Basis>{
    let d=sub(z.point,a.point);let length=norm(d);
    if !length.is_finite()||length<s.base{return None;}
    let x=scale(d,1./length);
    let raw=cross(add(a.normal,z.normal),x);let sine=norm(raw)*0.5;
    if !sine.is_finite()||sine<s.sine{return None;}
    let y=scale(raw,0.5/sine);
    let point=add(a.point,scale(d,0.5));
    Some(Basis{point,x,y,z:cross(x,y),length,
        angles:[dot(a.normal,x),dot(z.normal,x),dot(a.normal,z.normal)]})
}
fn proposal(first:Basis,second:Basis,s:&Search)->Option<Seed>{
    if (first.length-second.length).abs()>s.length||
        first.angles.into_iter().zip(second.angles).any(|(a,z)|(a-z).abs()>s.normal){return None;}
    let world=[second.x,second.y,second.z];let local=[first.x,first.y,first.z];
    let rotation=std::array::from_fn(|i|
        std::array::from_fn(|j|(0..3).map(|k|world[k][i]*local[k][j]).sum()));
    let translation=sub(second.point,mul(rotation,first.point));
    if translation.iter().any(|v|!v.is_finite()){return None;}
    Some(Seed{rotation,translation})
}
fn rows(first:&Bank,second:&Bank,edges:&[Pair],seed:&Seed,plan:&Plan,length:f64,
    remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<(usize,usize,f64)>>{
    *remaining=remaining.checked_sub(edges.len()).ok_or("E_LIMIT: complete signed native fit-only pair comparisons")?;
    let result=b.with_live_scope(|b|{
        b.reserve(u64::try_from(first.features.len()+second.features.len())?.checked_mul(96)
            .ok_or("E_LIMIT: prior-free inlier assignment tables")?)?;
        let mut a=vec![Best::none();first.features.len()];let mut z=vec![Best::none();second.features.len()];
        for &edge in edges{
            b.charge(128,c)?;
            let l=first.features[edge.from];let r=second.features[edge.to];
            let d=norm(sub(seed.position(l.point),r.point));
            if !d.is_finite()||d>length||dot(seed.direction(l.normal),r.normal)<plan.cosine{continue;}
            let score=(d/length).powi(2)+(edge.error/plan.signature_error).powi(2);
            a[edge.from].add(edge.to,score);z[edge.to].add(edge.from,score);
        }
        let mut out=Vec::new();
        for (i,pick) in a.into_iter().enumerate(){
            b.charge(24,c)?;
            if pick.unique(plan.ratio){
                let reverse=z[pick.candidate];
                if reverse.candidate==i&&reverse.unique(plan.ratio){
                    b.reserve(48)?;out.push((i,pick.candidate,pick.score));
                }
            }
        }
        let n=u64::try_from(out.len())?;
        b.charge(n.checked_mul(u64::from(n.checked_ilog2().unwrap_or(0)+1)*16)
            .ok_or("E_LIMIT: prior-free complete fit ordering")?,c)?;
        out.sort_unstable_by(|a,z|a.2.total_cmp(&z.2).then(a.0.cmp(&z.0)).then(a.1.cmp(&z.1)));
        Ok(out)
    })?;
    b.reserve(u64::try_from(result.capacity())?.checked_mul(48).ok_or("E_LIMIT: fit-only candidate assignments")?)?;
    Ok(result)
}
fn assignments(rows:&[(usize,usize,f64)],cap:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<(usize,usize)>>{
    let n=rows.len().min(cap);
    b.reserve(u64::try_from(n)?.checked_mul(32).ok_or("E_LIMIT: fitted original assignment roster")?)?;
    b.charge(u64::try_from(n)?.checked_mul(96).ok_or("E_LIMIT: order fitted original roster")?,c)?;
    let mut out=rows.iter().take(cap).map(|r|(r.0,r.1)).collect::<Vec<_>>();
    out.sort_unstable();
    Ok(out)
}
pub(super) fn fit(local:&Bank,world:&Bank,plan:&Plan,s:&Search,policy:&Value,remaining:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<(Seed,Value,Vec<(usize,usize,f64)>,usize)>{
    let before=*remaining;
    let (seed,proof,selected)=b.with_live_scope(|b|{
        let robust=&policy["robustOriginalConsensus"];
        let floor=count(&robust["minimumInliers"])?;
        let margin=count(&robust["minimumConsensusMargin"])?;
        let tolerance=positive(&robust["maximumConsensusResidualMetres"])?;
        let uncertainty=positive(&robust["maximumEquivalentActionMetres"])?;
        if !(4..=plan.fit_matches).contains(&floor)||!(1..=32).contains(&margin)||
            uncertainty>tolerance||tolerance>plan.seed_distance{
            return Err("E_SCOPE: native metric support must be observable inside the admitted correspondence aperture".into());
        }
        let count=local.features.len().checked_mul(world.features.len()).ok_or("E_LIMIT: complete original descriptor comparisons")?;
        *remaining=remaining.checked_sub(count).ok_or("E_LIMIT: signed prior-free original descriptor comparisons")?;
        let mut edges=Vec::new();
        for (from,a) in local.features.iter().enumerate(){for (to,z) in world.features.iter().enumerate(){
            b.charge(96,c)?;
            let error=descriptor(a,z);
            if error<=plan.signature_error{b.reserve(64)?;edges.push(Pair{from,to,error});}
        }}
        let edge_count=edges.len();
        b.reserve(u64::try_from(local.features.len()+world.features.len())?.checked_mul(16)
            .ok_or("E_LIMIT: original candidate basis membership tables")?)?;
        let mut local_active=vec![false;local.features.len()];let mut world_active=vec![false;world.features.len()];
        for &edge in &edges{
            b.charge(16,c)?;local_active[edge.from]=true;world_active[edge.to]=true;
        }
        let mut comparisons=0usize;
        let index=observed_index(world,&world_active,s,&mut comparisons,b,c)?;
        let indexed_world_pairs=comparisons;
        let binary_cost=u64::try_from(index.len().checked_ilog2().unwrap_or(0)+1)?*36;
        let edge_cost=u64::try_from(edges.len().checked_ilog2().unwrap_or(0)+1)?*64;
        let mut rings_visited=0usize;
        let mut tested=0usize;
        let mut known=BTreeSet::<Vec<(usize,usize)>>::new();
        let mut accepted=Vec::<(Seed,usize)>::new();
        for (i,&needed) in local_active.iter().enumerate(){
            if !needed{continue;}
            for (j,&other) in local_active.iter().enumerate().skip(i+1){
                b.charge(16,c)?;
                if !other{continue;}
                comparison_used(&mut comparisons,s.comparisons)?;
                b.charge(112,c)?;
                let Some(a)=basis(local.features[i],local.features[j],s)else{continue;};
                b.charge(binary_cost,c)?;
                // These monotone searches use the same subtractions as the
                // exact candidate predicate; they don't round in a separate
                // precomputed threshold that can hide an edge on the boundary.
                let low=index.partition_point(|entry|a.length-entry.observed.length>s.length);
                let high=index.partition_point(|entry|entry.observed.length-a.length<=s.length);
                for item in &index[low..high]{
                    rings_visited+=1;
                    for (target,z) in [(item.features,item.observed),
                        ([item.features[1],item.features[0]],item.observed.reversed())]{
                        comparison_used(&mut comparisons,s.comparisons)?;
                        b.charge(edge_cost,c)?;
                        if edges.binary_search_by_key(&(i,target[0]),|edge|(edge.from,edge.to)).is_err()
                            ||edges.binary_search_by_key(&(j,target[1]),|edge|(edge.from,edge.to)).is_err(){continue;}
                        b.charge(192,c)?;
                        let Some(rough)=proposal(a,z,s)else{continue;};
                        tested+=1;
                        if tested>s.hypotheses{return Err("E_LIMIT: signed prior-free pose work exhausted; no fit-only pose was selected".into());}
                        let candidate=b.with_live_scope(|b|{
                            let initial=rows(local,world,&edges,&rough,plan,plan.seed_distance,remaining,b,c)?;
                            if initial.len()<floor{return Ok(None);}
                            let ids=assignments(&initial,plan.fit_matches,b,c)?;
                            if known.contains(&ids){return Ok(None);}
                            b.reserve(u64::try_from(ids.len())?.checked_mul(32).ok_or("E_LIMIT: current fit-only assignment")?)?;
                            let mut proposed=ids.clone();
                            let mut result=None;
                            // Deterministic bounded correspondence/refit iteration.
                            // A nonconvergent discrete assignment contributes no pose.
                            for _ in 0..4{
                                let estimate=b.with_live_scope(|b|{
                                    b.reserve(u64::try_from(proposed.len())?.checked_mul(96).ok_or("E_LIMIT: active fit-only cohort")?)?;
                                    let x=proposed.iter().map(|p|local.features[p.0].point).collect::<Vec<_>>();
                                    let y=proposed.iter().map(|p|world.features[p.1].point).collect::<Vec<_>>();
                                    let Some((rotation,translation))=fit_original_metric_seed(&x,&y,policy,b,c)?else{return Ok(None);};
                                    let model=Seed{rotation,translation};
                                    let fitted=rows(local,world,&edges,&model,plan,tolerance,remaining,b,c)?;
                                    if fitted.len()<floor{return Ok(None);}
                                    let fitted_ids=assignments(&fitted,plan.fit_matches,b,c)?;
                                    Ok(Some((model,fitted_ids,fitted.len())))
                                })?;
                                let Some((model,fitted_ids,support))=estimate else{break;};
                                // Charge the returned roster before comparing or
                                // replacing the previous one; both are live here.
                                b.reserve(u64::try_from(fitted_ids.capacity())?.checked_mul(32).ok_or("E_LIMIT: retained fit-only reassignment")?)?;
                                if proposed==fitted_ids{result=Some((model,support));break;}
                                let before=u64::try_from(proposed.capacity())?.checked_mul(32).ok_or("E_LIMIT: retired fit-only reassignment")?;
                                proposed=fitted_ids;b.release(before);
                            }
                            Ok(Some((ids,result)))
                        })?;
                        let Some((ids,model))=candidate else{continue;};
                        b.reserve(u64::try_from(ids.len())?.checked_mul(32).and_then(|v|v.checked_add(160))
                            .ok_or("E_LIMIT: independent fit-only hypothesis catalog")?)?;
                        known.insert(ids);
                        if let Some(model)=model{b.reserve(192)?;accepted.push(model);}
                    }
                }
            }
        }
        let mut winner=None::<(usize,Seed,usize)>;
        for (i,&(seed,support)) in accepted.iter().enumerate(){
            b.charge(24,c)?;
            if winner.is_none_or(|(_,_,previous)|support>previous){winner=Some((i,seed,support));}
        }
        let Some((best,seed,support))=winner else{return Err("E_UNACCEPTED: insufficient distinctive original-shape overlap for prior-free registration".into());};
        let mut equivalent=0;
        for (i,&(other,count)) in accepted.iter().enumerate(){
            b.charge(32,c)?;
            if i==best||count.saturating_add(margin)<=support{continue;}
            for &feature in &local.features{
                b.charge(160,c)?;
                // Compare without subtracting two identical global origins;
                // use directed action intervals at every retained fit feature.
                use crate::owned_mechanics::interval::{Range,sqrt_range};
                let r=Range::exact;
                let norm=(0..3).fold(r(0.),|sum,i|{
                    let translation=r(seed.translation[i]).sub(r(other.translation[i]));
                    let delta=(0..3).fold(translation,|d,j|d.add(r(seed.rotation[i][j]).sub(r(other.rotation[i][j])).mul(r(feature.point[j]))));
                    sum.add(delta.square())
                });
                let extent=sqrt_range(norm,b,c)?;
                if !extent.defined||extent.high>uncertainty{
                    return Err("E_UNACCEPTED: competing original-fit metric camera poses are not equivalent".into());
                }
            }
            equivalent+=1;
        }
        let result=rows(local,world,&edges,&seed,plan,tolerance,remaining,b,c)?;
        let proof=json!({"schema":"asterion.native-original-depth-invariant-search/1","signedCoarsePoseUsed":false,
            "observedDescriptorPairs":edge_count,"testedBasisPairComparisons":comparisons,
            "actualWorldBasisIndexSize":index.len(),"worldPairsExaminedForIndex":indexed_world_pairs,
            "metricLengthWindowMatches":rings_visited,"lengthIndexSkipsOnlyDisjointMetricIntervals":true,
            "testedProperPoseHypotheses":tested,"distinctFitAssignmentsExamined":known.len(),
            "nearConsensusEquivalentFitPoses":equivalent,"winningOriginalFitPairs":support,
            "ambiguityScope":"admissible oriented original-depth pair bases and stable fit-only assignments",
            "worldCheckUsedForSearchScoringOrRefit":false,"actualMetricScalePreserved":true});
        Ok((seed,proof,result))
    })?;
    b.reserve(u64::try_from(selected.capacity())?.checked_mul(48)
        .and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: actual retained fit-only search evidence")?)?;
    Ok((seed,proof,selected,before-*remaining))
}

#[cfg(test)]
mod future_fixtures{
    use super::*;
    #[test]
    fn metric_index_recovers_both_compatible_pose_cohorts_and_refuses_a_tie()->Result<()>{
        // Two separate true rigid copies have the same residual and
        // independent correspondence support. A repetitive shape cannot
        // be assigned by sorted-window order or by appeal to the checks.
        let feature=|pixel:usize,point:Point|Feature{pixel,point,normal:[0.,0.,1.],
            curvature:[0.;4],principal:Some([pixel as f64,1.+pixel as f64]),salience:1.,axial_sigma:0.0001};
        let vertices=[[0.,0.,0.],[0.2,0.,0.04],[0.,0.38,0.06],[0.26,0.19,-0.01]];
        let local=Bank{width:3,features:vertices.into_iter().enumerate().map(|(i,p)|feature(i,p)).collect()};
        let world=Bank{width:3,features:[0.3,-0.3].into_iter().flat_map(|x|
            vertices.into_iter().enumerate().map(move |(i,p)|feature(i,add(p,[x,0.12,0.08])))).collect()};
        let plan=Plan{pixel_limit:27,features:16,tile:3,pairs:4096,fit_matches:4,check_matches:3,
            seed_distance:0.02,signature_error:0.02,curvature:0.001,cosine:0.99,ratio:0.8};
        let search=Search{comparisons:256,hypotheses:64,base:0.08,length:0.001,normal:0.01,sine:0.5};
        let policy=json!({"maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,
            "minimumNormalizedEigenGap":1e-6,"maximumRotationRadians":0.5,"maximumTranslationMetres":1.,
            "robustOriginalConsensus":{"minimumInliers":4,"minimumConsensusMargin":1,
                "maximumConsensusResidualMetres":0.002,"maximumEquivalentActionMetres":0.0001}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);let mut remaining=plan.pairs;
        let error=fit(&local,&world,&plan,&search,&policy,&mut remaining,&mut b,&c).err()
            .ok_or("both distinguishable original pose alternatives must remain unresolved")?;
        assert!(error.to_string().contains("competing original-fit metric camera poses"));
        Ok(())
    }
}

//! Character-specific rest-position fitting inside the existing skin path.
//! The caller supplies the metric relationships and permitted mobility. No
//! anatomical template, hidden bend direction or canonical identity is added.
use super::{add,array,count,cross,dot,finite,norm,number,positive,scale,sub,vector,Point,Policy};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

enum Relation{
    Distance([usize;2]),Proportion([usize;4]),Angle([usize;3]),
    SignedVolume([usize;4]),SegmentClearance([usize;4]),
    WeightedPlane{terms:Vec<(usize,f64)>,normal:Point,offset:f64},
}
struct Constraint<'a>{id:&'a str,kind:&'a str,relation:Relation,minimum:f64,maximum:f64,tolerance:f64}
struct Domain<'a>{constraints:Vec<Constraint<'a>>,mobility:Vec<f64>,travel:Vec<f64>,sweeps:usize,backtracks:usize,reconstruction:f64}
fn joint(v:&Value,n:usize)->Result<usize>{let i=count(v)?;if i>=n{Err("E_SCOPE: rest constraint joint outside actual hierarchy".into())}else{Ok(i)}}
fn checked_point(p:Point)->Result<Point>{Ok([finite(p[0])?,finite(p[1])?,finite(p[2])?])}
fn indices<const N:usize>(v:&Value,n:usize)->Result<[usize;N]>{
    let rows=array(v)?;if rows.len()!=N{return Err("E_SHAPE: rest relationship joint incidence".into())}
    let mut out=[0;N];for(i,v)in rows.iter().enumerate(){out[i]=joint(v,n)?;}Ok(out)
}
fn parse<'a>(spec:&'a Value,n:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Domain<'a>>{
    if spec["schema"]!="asterion.character-rest-constraints/1"||spec["lengthUnit"]!="m"{
        return Err("E_TYPE: explicit metric character rest constraints".into())
    }
    let fields=spec.as_object().ok_or("E_TYPE: character rest constraint record")?;
    if fields.keys().any(|key|!matches!(key.as_str(),"schema"|"frame"|"lengthUnit"|"movableJoints"|"constraints"|
        "maximumSweeps"|"maximumBacktracks"|"maximumReconstructionResidualMetres")){
        return Err("E_TYPE: unsupported character rest constraint authority".into())
    }
    let movable=array(&spec["movableJoints"])?;let rows=array(&spec["constraints"])?;
    let sweeps=count(&spec["maximumSweeps"])?;let backtracks=count(&spec["maximumBacktracks"])?;
    if n==0||n>p.joints||movable.len()>n||rows.is_empty()||rows.len()>p.pairs||sweeps==0||sweeps>p.iterations||backtracks==0||backtracks>p.iterations{
        return Err("E_LIMIT: character rest solver exceeds admitted joints, relationships or iterations".into())
    }
    let workspace=n.checked_mul(4096).and_then(|v|v.checked_add(rows.len().checked_mul(4096)?))
        .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: character rest fitting workspace")?;
    b.reserve(u64::try_from(workspace)?)?;
    let mut mobility=vec![0.;n];let mut travel=vec![0.;n];let mut requested=BTreeSet::new();
    for row in movable{
        b.charge(32,c)?;let i=joint(&row["joint"],n)?;
        if row.as_object().is_none_or(|v|v.len()!=3)||!requested.insert(i){return Err("E_SCOPE: unique explicit rest-joint mobility".into())}
        mobility[i]=positive(&row["mobility"])?;travel[i]=positive(&row["maximumDisplacementMetres"])?;
        if mobility[i]>1.{return Err("E_RANGE: normalized positive rest-joint mobility".into())}
    }
    let mut constraints=Vec::with_capacity(rows.len());let mut ids=BTreeSet::new();let mut touched=BTreeSet::new();
    for row in rows{
        b.charge(96,c)?;
        let id=row["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact rest constraint identity")?;
        b.reserve((id.len()as u64).checked_mul(4).ok_or("E_LIMIT: retained rest constraint labels")?)?;
        b.charge((id.len()as u64).checked_add(32).and_then(|v|v.checked_mul(u64::from(rows.len().max(1).ilog2())+1))
            .ok_or("E_LIMIT: rest constraint identity work")?,c)?;
        if !ids.insert(id){return Err("E_IDENTITY: duplicate character rest constraint".into())}
        let kind=row["kind"].as_str().ok_or("E_TYPE: character-specific rest relationship")?;
        let minimum=number(&row["minimum"])?;let maximum=number(&row["maximum"])?;let tolerance=positive(&row["tolerance"])?;
        if minimum>maximum{return Err("E_RANGE: ordered character rest relationship interval".into())}
        let relation=match kind{
            "distance"=>{let ids=indices::<2>(&row["joints"],n)?;
                if ids[0]==ids[1]||minimum<0.{return Err("E_SCOPE: distinct rest-distance endpoints and nonnegative metric interval".into())}
                touched.extend(ids);Relation::Distance(ids)},
            "proportion"=>{let ids=indices::<4>(&row["joints"],n)?;
                if ids[0]==ids[1]||ids[2]==ids[3]||minimum<0.{return Err("E_SCOPE: actual character segment proportions".into())}
                touched.extend(ids);Relation::Proportion(ids)},
            "angle"=>{let ids=indices::<3>(&row["joints"],n)?;
                if ids[0]==ids[1]||ids[1]==ids[2]||ids[0]==ids[2]||minimum<0.||maximum>std::f64::consts::PI{
                    return Err("E_SCOPE: distinct actual rest-angle joints and radian interval".into())}
                touched.extend(ids);Relation::Angle(ids)},
            "signed-volume"|"segment-clearance"=>{
                let ids=indices::<4>(&row["joints"],n)?;
                if ids.into_iter().collect::<BTreeSet<_>>().len()!=4||kind=="segment-clearance"&&minimum<0.{
                    return Err("E_SCOPE: metric relationship needs four distinct joints and nonnegative clearance".into())
                }
                touched.extend(ids);
                if kind=="signed-volume"{Relation::SignedVolume(ids)}else{Relation::SegmentClearance(ids)}
            },
            "weighted-plane"=>{
                let joints=array(&row["joints"])?;let weights=array(&row["weights"])?;
                if joints.is_empty()||joints.len()>n||weights.len()!=joints.len(){return Err("E_SHAPE: exact weighted rest support".into())}
                b.reserve(u64::try_from(joints.len())?.checked_mul(64).ok_or("E_LIMIT: weighted rest constraint support")?)?;
                let mut terms=Vec::with_capacity(joints.len());let mut unique=BTreeSet::new();let mut total=0.;
                for(i,w)in joints.iter().zip(weights){b.charge(24,c)?;let i=joint(i,n)?;let w=positive(w)?;
                    if !unique.insert(i){return Err("E_SCOPE: repeated joint in weighted rest support".into())}
                    total=finite(total+w)?;terms.push((i,w));touched.insert(i);}
                for(_,weight)in &mut terms{*weight/=total;}
                let normal=vector::<3>(&row["normal"])?;let length=finite(norm(normal))?;
                if length==0.{return Err("E_UNIDENTIFIED: rest contact or balance plane has no direction".into())}
                Relation::WeightedPlane{terms,normal:scale(normal,length.recip()),offset:number(&row["offsetMetres"])?}
            },_=>return Err("E_TYPE: unsupported character rest relationship".into()),
        };
        let fields=row.as_object().ok_or("E_TYPE: character rest relationship record")?;
        if fields.keys().any(|key|!matches!(key.as_str(),"id"|"kind"|"joints"|"minimum"|"maximum"|"tolerance")&&
            !(kind=="weighted-plane"&&matches!(key.as_str(),"weights"|"normal"|"offsetMetres"))){
            return Err("E_TYPE: unsupported rest relationship parameter".into())
        }
        constraints.push(Constraint{id,kind,relation,minimum,maximum,tolerance});
    }
    if requested.iter().any(|i|!touched.contains(i)){return Err("E_SCOPE: movable rest joints require explicit relationships".into())}
    Ok(Domain{constraints,mobility,travel,sweeps,backtracks,reconstruction:positive(&spec["maximumReconstructionResidualMetres"])?})
}
// Minimize squared distance on the compact segment parameter square.
// Enumerate its four clamped edges and the interior stationary point. A
// parallel pair is covered by its edges. No guessed separating normal.
fn closest(x:&[Point],ids:[usize;4],p:&Policy)->Result<(f64,f64,Point,f64)>{
    let [a,z,u,v]=ids.map(|i|x[i]);
    let first=sub(z,a);let second=sub(v,u);let origin=sub(a,u);
    let aa=finite(dot(first,first))?;let zz=finite(dot(second,second))?;
    if aa.sqrt()<=p.minimum_edge||zz.sqrt()<=p.minimum_edge{return Err("E_UNIDENTIFIED: collapsed segment in rest clearance".into())}
    let az=finite(dot(first,second))?;let ac=finite(dot(first,origin))?;let zc=finite(dot(second,origin))?;
    let mut best=(0.,0.,origin,f64::INFINITY);
    let mut consider=|s:f64,t:f64|->Result<()>{
        let s=finite(s)?.clamp(0.,1.);let t=finite(t)?.clamp(0.,1.);
        let delta=checked_point(sub(add(origin,scale(first,s)),scale(second,t)))?;
        let distance=finite(norm(delta))?;
        if distance<best.3{best=(s,t,delta,distance);}
        Ok(())
    };
    for edge in [0.,1.]{consider(edge,(zc+az*edge)/zz)?;consider((az*edge-ac)/aa,edge)?;}
    let plane=cross(first,second);
    let determinant=finite(dot(plane,plane))?;
    if determinant>0.{
        // Cross products preserve precision for nearly parallel axes.
        let s=finite(dot(cross(second,origin),plane)/determinant)?;
        let t=finite(dot(cross(first,origin),plane)/determinant)?;
        if (0.0..=1.).contains(&s)&&(0.0..=1.).contains(&t){consider(s,t)?;}
    }
    Ok(best)
}
impl Constraint<'_>{
    fn residual(&self,value:f64)->f64{(self.minimum-value).max(value-self.maximum).max(0.)}
    fn observe(&self,x:&[Point],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        b.charge(96,c)?;
        finite(match &self.relation{
            Relation::Distance([a,z])=>norm(sub(x[*a],x[*z])),
            Relation::Proportion([a,z,u,v])=>{
                let denominator=finite(norm(sub(x[*u],x[*v])))?;
                if denominator<=p.minimum_edge{return Err(format!("E_UNIDENTIFIED: rest proportion {} has unresolved denominator",self.id).into())}
                norm(sub(x[*a],x[*z]))/denominator
            },
            Relation::Angle([a,pivot,z])=>{
                let u=sub(x[*a],x[*pivot]);let v=sub(x[*z],x[*pivot]);let lu=finite(norm(u))?;let lv=finite(norm(v))?;
                if lu<=p.minimum_edge||lv<=p.minimum_edge{return Err(format!("E_UNIDENTIFIED: rest angle {} has unresolved arm",self.id).into())}
                let u=scale(u,lu.recip());let v=scale(v,lv.recip());libm::atan2(norm(cross(u,v)),dot(u,v))
            },
            Relation::SignedVolume([a,z,u,v])=>{
                dot(sub(x[*z],x[*a]),cross(sub(x[*u],x[*a]),sub(x[*v],x[*a])))/6.
            },
            Relation::SegmentClearance(ids)=>{b.charge(768,c)?;closest(x,*ids,p)?.3},
            Relation::WeightedPlane{terms,normal,offset}=>{
                let mut center=[0.;3];for(i,w)in terms{b.charge(24,c)?;center=checked_point(add(center,scale(x[*i],*w)))?;}
                dot(center,*normal)-*offset
            },
        })
    }
    fn gradient(&self,x:&[Point],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<usize,Point>>{
        b.charge(192,c)?;let mut result=BTreeMap::<usize,Point>::new();
        let mut insert=|i:usize,v:Point|->Result<()>{let current=result.entry(i).or_insert([0.;3]);*current=checked_point(add(*current,v))?;Ok(())};
        match &self.relation{
            Relation::Distance([a,z])=>{
                let delta=sub(x[*a],x[*z]);let length=finite(norm(delta))?;
                if length<=p.minimum_edge{return Err(format!("E_UNIDENTIFIED: rest distance {} has no measured correction direction",self.id).into())}
                let direction=scale(delta,length.recip());insert(*a,direction)?;insert(*z,scale(direction,-1.))?;
            },
            Relation::Proportion([a,z,u,v])=>{
                let numerator=sub(x[*a],x[*z]);let denominator=sub(x[*u],x[*v]);
                let first=finite(norm(numerator))?;let second=finite(norm(denominator))?;
                if first<=p.minimum_edge||second<=p.minimum_edge{return Err(format!("E_UNIDENTIFIED: rest proportion {} has no resolved correction direction",self.id).into())}
                let a_dir=scale(scale(numerator,first.recip()),second.recip());
                let z_dir=scale(scale(denominator,second.recip()),-finite(first/second/second)?);
                insert(*a,a_dir)?;insert(*z,scale(a_dir,-1.))?;insert(*u,z_dir)?;insert(*v,scale(z_dir,-1.))?;
            },
            Relation::Angle([a,pivot,z])=>{
                let u=sub(x[*a],x[*pivot]);let v=sub(x[*z],x[*pivot]);let lu=finite(norm(u))?;let lv=finite(norm(v))?;
                if lu<=p.minimum_edge||lv<=p.minimum_edge{return Err("E_UNIDENTIFIED: unresolved rest-angle arm".into())}
                let u=scale(u,lu.recip());let v=scale(v,lv.recip());let sine=finite(norm(cross(u,v)))?;let cosine=finite(dot(u,v))?;
                if sine==0.{return Err(format!("E_UNIDENTIFIED: rest angle {} supplies no bend-plane direction",self.id).into())}
                let first=scale(sub(scale(u,cosine),v),lu.recip()/sine);
                let last=scale(sub(scale(v,cosine),u),lv.recip()/sine);
                insert(*a,first)?;insert(*z,last)?;insert(*pivot,scale(add(first,last),-1.))?;
            },
            Relation::SignedVolume([a,z,u,v])=>{
                let e=sub(x[*z],x[*a]);let f=sub(x[*u],x[*a]);let g=sub(x[*v],x[*a]);
                let dz=scale(cross(f,g),1./6.);let du=scale(cross(g,e),1./6.);let dv=scale(cross(e,f),1./6.);
                insert(*z,dz)?;insert(*u,du)?;insert(*v,dv)?;insert(*a,scale(add(add(dz,du),dv),-1.))?;
            },
            Relation::SegmentClearance(ids)=>{
                b.charge(768,c)?;
                let (s,t,distance,length)=closest(x,*ids,p)?;
                if length<=p.minimum_edge{return Err("E_UNIDENTIFIED: intersecting rest segments need an observed separating direction".into())}
                let direction=scale(distance,length.recip());
                for (i,w) in ids.iter().zip([1.-s,s,t-1.,-t]){insert(*i,scale(direction,w))?;}
            },
            Relation::WeightedPlane{terms,normal,..}=>for(i,w)in terms{b.charge(24,c)?;insert(*i,scale(*normal,*w))?;},
        }
        Ok(result)
    }
}
fn observations(rows:&[Constraint<'_>],x:&[Point],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(bool,Vec<Value>)>{
    let mut all=true;let mut report=Vec::with_capacity(rows.len());
    for row in rows{
        let value=row.observe(x,p,b,c)?;let residual=row.residual(value);let satisfied=residual<=row.tolerance;all&=satisfied;
        report.push(json!({"id":row.id,"kind":row.kind,"observed":value,"allowed":[row.minimum,row.maximum],
            "tolerance":row.tolerance,"residual":residual,"satisfied":satisfied}));
    }Ok((all,report))
}
pub(super) fn fit(original:&[Point],anchors:&BTreeMap<usize,Point>,spec:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Point>,Value)>{
    let answer=b.with_live_scope(|b|{
        let domain=parse(spec,original.len(),p,b,c)?;let mut x=original.to_vec();let mut trial=original.to_vec();
        for(&joint,&point)in anchors{
            if joint>=x.len()||domain.mobility[joint]!=0.{return Err("E_SCOPE: observed anatomical anchors cannot become movable rest guesses".into())}
            x[joint]=checked_point(point)?;
        }
        let mut sweeps=0usize;let mut projected=0usize;
        let report=loop{
            let(satisfied,observed)=observations(&domain.constraints,&x,p,b,c)?;
            if satisfied{break observed}
            if sweeps==domain.sweeps{
                let failures=observed.iter().filter(|row|row["satisfied"]!=true).map(|row|row["id"].as_str().unwrap_or("unknown")).collect::<Vec<_>>();
                return Err(format!("E_INCOMPLETE: bounded rest fitting did not satisfy {:?}; feasibility remains unresolved",failures).into())
            }
            let mut progress=false;
            for row in &domain.constraints{
                let value=row.observe(&x,p,b,c)?;let residual=row.residual(value);
                if residual<=row.tolerance{continue}
                let gradient=row.gradient(&x,p,b,c)?;let mut denominator=0.;
                for(i,g)in &gradient{b.charge(24,c)?;denominator=finite(denominator+domain.mobility[*i]*dot(*g,*g))?;}
                if denominator<=0.{return Err(format!("E_UNIDENTIFIED: constraint {} has no resolved permitted correction direction",row.id).into())}
                let step=finite((value.clamp(row.minimum,row.maximum)-value)/denominator)?;let mut fraction=1.;let mut accepted=false;
                for _ in 0..domain.backtracks{
                    b.charge(u64::try_from(x.len())?.checked_mul(8).ok_or("E_LIMIT: rest candidate copy work")?,c)?;
                    trial.copy_from_slice(&x);
                    for(i,g)in &gradient{
                        if domain.mobility[*i]==0.{continue}
                        let moved=checked_point(add(x[*i],scale(*g,finite(step*fraction*domain.mobility[*i])?)))?;
                        let displacement=sub(moved,original[*i]);let length=finite(norm(displacement))?;
                        trial[*i]=if length>domain.travel[*i]{checked_point(add(original[*i],scale(displacement,domain.travel[*i]/length)))?}else{moved};
                    }
                    match row.observe(&trial,p,b,c){
                        Ok(candidate)if row.residual(candidate)<residual=>{
                            x.copy_from_slice(&trial);accepted=true;progress=true;projected=projected.checked_add(1).ok_or("E_LIMIT: rest projections")?;break
                        },
                        Ok(_)=>{},
                        Err(error)if error.to_string().starts_with("E_UNIDENTIFIED:")=>{},
                        Err(error)=>return Err(error),
                    }
                    fraction*=0.5;if fraction==0.{break}
                }
                if !accepted{continue}
            }
            sweeps+=1;
            if !progress{return Err("E_INCOMPLETE: rest constraints stalled within permitted mobility; feasibility remains unresolved".into())}
        };
        let mut moved=Vec::new();
        for(i,point)in x.iter().enumerate(){
            b.charge(32,c)?;
            if let Some(anchor)=anchors.get(&i){if point!=anchor{return Err("E_INVARIANT: rest fitting moved exact observed anchor".into())}}
            else if domain.mobility[i]==0.{if point!=&original[i]{return Err("E_INVARIANT: rest fitting moved protected world joint".into())}}
            else{let displacement=finite(norm(sub(*point,original[i])))?;
                // Rounding at the explicitly requested sphere is checked
                // against the separate reconstruction tolerance as well.
                if displacement>domain.travel[i]+domain.reconstruction{return Err("E_UNACCEPTED: rest fitting exceeded permitted movement".into())}
                if displacement>0.{moved.push(json!({"joint":i,"worldDisplacementMetres":displacement,
                    "maximumDisplacementMetres":domain.travel[i],"sourcePositionMetres":original[i],"fittedPositionMetres":point}));}
            }
        }
        let witness=json!({"state":"constraints-satisfied-within-declared-tolerances","method":"bounded-coupled-position-projection",
            "sweeps":sweeps,"acceptedProjections":projected,"constraints":report,"movedJoints":moved,
            "evidenceFixedJoints":anchors.keys().copied().collect::<Vec<_>>(),"protectedTargetWorldPositionsPreserved":true,
            "orientationsAndScalesInvented":false,"globalOptimumEstablished":false,"physicalContactOrCollisionProved":false,
            "independentEmpiricalAcceptance":"pending","canonicalWrite":false});
        Ok((x,witness))
    })?;
    let bytes=crate::native_program::value_bytes(&answer.1,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes.checked_add((answer.0.len()as u64).checked_mul(24).ok_or("E_LIMIT: fitted rest point storage")?).ok_or("E_LIMIT: fitted rest report storage")?)?;
    Ok(answer)
}
pub(super) fn verify(x:&[Point],spec:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let report=b.with_live_scope(|b|{
        let domain=parse(spec,x.len(),p,b,c)?;let(satisfied,rows)=observations(&domain.constraints,x,p,b,c)?;
        if !satisfied{return Err("E_UNACCEPTED: actual rebuilt rest hierarchy violates a declared character constraint".into())}
        Ok(json!({"state":"actual-rest-constraints-satisfied","constraints":rows,"independentEmpiricalAcceptance":"pending",
            "scope":"supplied metric joint relationships; surface contact and dynamic stability require separate evidence"}))
    })?;
    let bytes=crate::native_program::value_bytes(&report,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes)?;Ok(report)
}

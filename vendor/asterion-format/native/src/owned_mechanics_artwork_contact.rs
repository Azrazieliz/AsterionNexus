//! Independent planar contact proof for the actual retained QP Hermite path.
//! Use directed Bernstein control hulls, not approximate stationary roots.
use super::{bytes,continuous::bernstein_cell,copy,cycle,interval::Range,real,size,vector,Budget,Result,Value};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

struct Row{source:Value,coefficients:BTreeMap<usize,Range>,right:Range,equal:bool}
struct Facet<'a>{region:&'a str,ordinal:usize,points:[usize;3],positive:bool}

fn add_coefficient(row:&mut BTreeMap<usize,Range>,index:usize,value:Range,b:&mut Budget)->Result<()>{
    if value.low==0.&&value.high==0.{return Ok(());}
    if !row.contains_key(&index){b.reserve(112)?;}
    row.entry(index).and_modify(|total|*total=total.add(value)).or_insert(value);
    Ok(())
}
fn pair(value:&Value)->Result<[f64;2]>{
    let fields=value.as_array().filter(|x|x.len()==2).ok_or("E_BINDING: original planar two-axis coordinate")?;
    Ok([real(&fields[0])?,real(&fields[1])?])
}
fn label(value:&Value)->Result<&str>{
    value.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_BINDING: actual original planar region or contact identity".into())
}
fn original_rows<'a>(inputs:&'a Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Row>,Vec<Facet<'a>>)> {
    let regions=inputs["regions"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual original artwork region incidence")?;
    let contacts=inputs["contacts"].as_array().ok_or("E_BINDING: actual original artwork contact catalog")?;
    b.reserve(bytes(regions.len(),256)?.checked_add(bytes(contacts.len(),128)?).ok_or("E_LIMIT: original artwork incidence")?)?;
    let mut domain=BTreeMap::new();let mut rows=Vec::new();let mut facets=Vec::new();let mut offset=0usize;
    for region in regions{
        b.charge(32,c)?;
        let id=label(&region["id"])?;
        let points=region["positions"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: original artwork positions")?;
        let next=offset.checked_add(points.len().checked_mul(2).ok_or("E_LIMIT: actual original artwork coordinate domain")?)
            .ok_or("E_LIMIT: actual original artwork coordinate prefix")?;
        if next>n{return Err("E_BINDING: original region domain exceeds actual produced planar phase".into());}
        if domain.insert(id,(offset,points.len())).is_some(){return Err("E_BINDING: duplicate original planar region".into());}
        let mut seen=BTreeSet::new();
        for raw in region["anchors"].as_array().ok_or("E_BINDING: original artwork anchors")?{
            b.charge(64,c)?;b.reserve(1152)?;
            let point=size(raw)?;
            let original=pair(points.get(point).ok_or("E_BINDING: exact local original anchor point")?)?;
            if !seen.insert(point){return Err("E_BINDING: duplicate original artwork anchor".into());}
            for axis in 0..2{
                let mut coefficients=BTreeMap::new();
                add_coefficient(&mut coefficients,offset+2*point+axis,Range::exact(1.),b)?;
                rows.push(Row{source:json!({"region":id,"anchor":point,"axis":axis}),coefficients,right:Range::exact(original[axis]),equal:true});
            }
        }
        let faces=region["faces"].as_array().filter(|values|!values.is_empty()).ok_or("E_BINDING: original native artwork faces")?;
        let mut seen_faces=BTreeSet::new();
        for (ordinal,face) in faces.iter().enumerate(){
            b.charge(80,c)?;b.reserve(160)?;
            let ids=face.as_array().filter(|indices|indices.len()==3).ok_or("E_BINDING: original artwork triangle incidence")?;
            let ids=[size(&ids[0])?,size(&ids[1])?,size(&ids[2])?];
            let [p,q,r]=ids.map(|i|points.get(i).ok_or("E_BINDING: original artwork face outside its region").and_then(|value|
                value.as_array().ok_or("E_BINDING: original artwork face has no point")));
            let [p,q,r]=[p?,q?,r?];
            let xyz=|row:&[Value]|->Result<[f64;2]>{
                if row.len()!=2{return Err("E_BINDING: actual original artwork plane coordinates".into());}
                Ok([real(&row[0])?,real(&row[1])?])
            };
            let mut key=ids;key.sort_unstable();
            if !seen_faces.insert(key){return Err("E_BINDING: repeated native artwork facet".into());}
            let orientation=crate::native_geometry::orientation_2d([xyz(p)?,xyz(q)?,xyz(r)?],b,c)?;
            if orientation.is_eq(){return Err("E_EVIDENCE: original native artwork facet has no exact winding".into());}
            facets.push(Facet{region:id,ordinal,points:ids.map(|i|offset+2*i),positive:orientation.is_gt()});
        }
        offset=next;
    }
    if offset!=n{return Err("E_BINDING: incomplete original physical planar phase domain".into());}
    let mut identities=BTreeSet::new();
    for contact in contacts{
        b.charge(48,c)?;
        let id=label(&contact["id"])?;
        if !identities.insert(id){return Err("E_BINDING: duplicate original artwork contact".into());}
        let equal=match contact["kind"].as_str(){Some("attachment")=>true,Some("halfspace")=>false,
            _=>return Err("E_TYPE: actual native original planar attachment or halfspace".into())};
        let offset=pair(&contact["offset"])?;
        let normal=if equal{[0.,0.]}else{let normal=pair(&contact["normal"])?;
            if normal==[0.,0.]{return Err("E_BINDING: original planar contact needs its nonzero oriented normal".into());}
            normal};
        for axis in 0..if equal{2}else{1}{
            b.reserve(1024)?;
            let mut coefficients=BTreeMap::new();
            for (side,sign) in [("left",1.),("right",-1.)]{
                let participant=&contact[side];
                if side=="right"&&participant.is_null(){continue;}
                let id=label(&participant["region"])?;
                let &(base,count)=domain.get(id).ok_or("E_BINDING: original planar contact references an unknown region")?;
                let members=participant["points"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: original weighted contact points")?;
                for member in members{
                    b.charge(64,c)?;
                    let point=size(&member["point"])?;
                    if point>=count{return Err("E_BINDING: original contact point exceeds its exact local region".into());}
                    let weight=Range::exact(sign*real(&member["weight"])?);
                    if equal{add_coefficient(&mut coefficients,base+2*point+axis,weight,b)?;}
                    else{for (i,&orientation) in normal.iter().enumerate(){
                        add_coefficient(&mut coefficients,base+2*point+i,weight.mul(Range::exact(orientation)),b)?;
                    }}
                }
            }
            let right=if equal{Range::exact(offset[axis])}else{
                Range::exact(normal[0]).mul(Range::exact(offset[0])).add(Range::exact(normal[1]).mul(Range::exact(offset[1])))
            };
            let source=if equal{json!({"contact":id,"axis":axis})}else{json!({"contact":id})};
            rows.push(Row{source,coefficients,right,equal});
        }
    }
    Ok((rows,facets))
}

fn project(row:&Row,state:&[f64],position:bool,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut value=if position{Range::exact(0.).sub(row.right)}else{Range::exact(0.)};
    for (&index,&coefficient) in &row.coefficients{
        b.charge(24,c)?;
        let coordinate=state.get(index).copied().ok_or("E_BINDING: original planar projection leaves actual produced phase")?;
        value=value.add(coefficient.mul(Range::exact(coordinate)));
    }
    Ok(value)
}
fn classify(range:Range,tolerance:f64,equal:bool)->(bool,bool){
    if !range.defined{return (false,false);}
    let proved=range.low>=-tolerance&&(!equal||range.high<=tolerance);
    let violated=range.high< -tolerance||equal&&range.low>tolerance;
    (proved,violated)
}
fn certify<const N:usize>(controls:[Range;N],classify:impl Fn(Range)->(bool,bool),depth:usize,min:f64,left:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<(bool,Option<[f64;2]>,Value,usize)>{
    let mut pending=Vec::new();
    b.reserve(bytes(depth+2,32)?)?;
    pending.try_reserve_exact(depth+2)?;
    pending.push((0.,1.,0usize));
    let (mut end,mut unresolved,mut visits)=(0.,false,0usize);
    let (mut low,mut high)=(f64::INFINITY,f64::NEG_INFINITY);
    let mut witness=Value::Null;
    while let Some((a,z,tier))=pending.pop(){
        b.charge(if N==7{512}else{96},c)?;
        if a!=end||z<=a{return Err("E_INVARIANT: directed artwork partition lost native clock coverage".into());}
        if *left==0{unresolved=true;break;}
        *left-=1;visits+=1;
        let cell=bernstein_cell(controls,Range::interval(a,z));
        let (proved,violated)=classify(cell);
        let middle=a+(z-a)*0.5;
        if violated{
            witness=json!({"parameter":[a,z],"directedBounds":[cell.low,cell.high]});
            break;
        }
        if !proved{
            // A definite interior point can reject the path even when the
            // full hull also includes valid states on either side.
            let point=bernstein_cell(controls,Range::exact(middle));
            if classify(point).1{
                witness=json!({"parameter":[middle,middle],"directedBounds":[point.low,point.high]});
                break;
            }
            if tier<depth&&z-a>min&&middle>a&&middle<z{
                pending.push((middle,z,tier+1));pending.push((a,middle,tier+1));continue;
            }
            unresolved=true;
        }
        if cell.defined{low=low.min(cell.low);high=high.max(cell.high);}
        end=z;
    }
    let complete=end==1.&&!unresolved&&witness.is_null();
    Ok((complete,complete.then_some([low,high]),witness,visits))
}

struct Phase<'a>{q0:&'a[f64],v0:&'a[f64],q1:&'a[f64],v1:&'a[f64],third:Range}
fn area_controls(points:[usize;3],positive:bool,phase:&Phase<'_>,b:&mut Budget,c:&AtomicBool)->Result<[Range;7]>{
    let edge=|a:usize,z:usize|->[Range;4]{
        let delta=|phase:&[f64]|{
            if phase[z]==phase[a]{Range::exact(0.)}
            else{Range::exact(phase[z]).sub(Range::exact(phase[a]))}
        };
        let [q0,q1,v0,v1]=[phase.q0,phase.q1,phase.v0,phase.v1].map(delta);
        [q0,q0.add(v0.mul(phase.third)),q1.sub(v1.mul(phase.third)),q1]
    };
    let [p,q,r]=points;
    let [x,y,u,v]=[edge(p,q),edge(p+1,q+1),edge(p,r),edge(p+1,r+1)];
    let sign=Range::exact(if positive{1.}else{-1.});
    b.charge(160,c)?;
    // If all edge velocities are exactly zero and corresponding exact
    // endpoint differences agree, the triangle has constant directed
    // geometry even if its world vertices all translated together.
    let fixed_edge=|a:usize,z:usize,controls:[Range;4]|{
        phase.v0[a]==phase.v0[z]&&phase.v1[a]==phase.v1[z]&&controls[0].defined&&controls[0].low==controls[0].high
            &&controls[3].defined&&controls[3].low==controls[3].high&&controls[0].low==controls[3].low
    };
    if fixed_edge(p,q,x)&&fixed_edge(p+1,q+1,y)&&fixed_edge(p,r,u)&&fixed_edge(p+1,r+1,v){
        return Ok([x[0].mul(v[0]).sub(y[0].mul(u[0])).mul(sign);7]);
    }
    let factors3=[1.,3.,3.,1.];let factors6=[1.,6.,15.,20.,15.,6.,1.];
    let mut values=[Range::exact(0.);7];
    for i in 0..4{for j in 0..4{
        b.charge(128,c)?;
        let scale=Range::exact(factors3[i]*factors3[j]).div(Range::exact(factors6[i+j]));
        let det=x[i].mul(v[j]).sub(y[i].mul(u[j]));
        values[i+j]=values[i+j].add(det.mul(scale).mul(sign));
    }}
    Ok(values)
}

struct PairPolicy{pairs:Vec<[usize;2]>,margin:f64}
fn read_pair_policy(program:&Value,facets:&[Facet<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<PairPolicy>>{
    let Some(policy)=super::optional(program,"artworkPlanarPairSeparation")else{return Ok(None);};
    if policy["schema"]!="asterion.native-planar-nonincident-separation/1"{
        return Err("E_SCOPE: separately signed planar nonincident facet separation".into());
    }
    let margin=real(&policy["orientedClearancePixelsSquared"])?;
    if margin<0.{return Err("E_SCOPE: nonnegative planar oriented separation margin".into());}
    let requests=policy["pairs"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: explicitly enrolled native planar pairs")?;
    let (mut lookup,mut seen,mut pairs)=(BTreeMap::new(),BTreeSet::new(),Vec::new());
    b.reserve(bytes(facets.len(),112)?.checked_add(bytes(requests.len(),128)?).ok_or("E_LIMIT: original nonincident planar pair index")?)?;
    for (index,facet) in facets.iter().enumerate(){
        b.charge(16,c)?;lookup.insert((facet.region,facet.ordinal),index);
    }
    pairs.try_reserve_exact(requests.len())?;
    for request in requests{
        b.charge(32,c)?;
        let region=label(&request["region"])?;
        let pair=request["faces"].as_array().filter(|v|v.len()==2).ok_or("E_SCOPE: two original same-region face identities")?;
        let mut ids=[0;2];
        for axis in 0..2{
            ids[axis]=*lookup.get(&(region,size(&pair[axis])?)).ok_or("E_BINDING: original planar proof pair face is absent")?;
        }
        ids.sort_unstable();
        if ids[0]==ids[1]||facets[ids[0]].points.iter().any(|p|facets[ids[1]].points.contains(p))||!seen.insert(ids){
            return Err("E_SCOPE: only distinct, nonincident original artwork faces can be enrolled in this strict proof".into());
        }
        pairs.push(ids);
    }
    Ok(Some(PairPolicy{pairs,margin}))
}

fn prove_separation(a:&Facet<'_>,z:&Facet<'_>,phase:&Phase<'_>,margin:f64,depth:usize,min:f64,left:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    // The signed support halfplane of every moving original edge is
    // reconstructed against every vertex of the other actual triangle.
    // Unlike a fixed world axis, these tests move with the real facets.
    b.reserve(bytes(6*3*7,std::mem::size_of::<Range>())?)?;
    let mut axes=[[[Range::exact(0.);7];3];6];
    for (side,(first,second)) in [(a,z),(z,a)].into_iter().enumerate(){
        for e in 0..3{for j in 0..3{
            axes[3*side+e][j]=area_controls([first.points[e],first.points[(e+1)%3],second.points[j]],first.positive,phase,b,c)?;
        }}
    }
    let mut pending=Vec::new();b.reserve(bytes(depth+2,32)?)?;
    pending.try_reserve_exact(depth+2)?;pending.push((0.,1.,0usize));
    let mut end=0.;let mut witness=Value::Null;let mut unresolved=false;let mut visited=0;
    while let Some((start,finish,level))=pending.pop(){
        b.charge(128,c)?;
        if start!=end||finish<=start{return Err("E_INVARIANT: actual planar pair partition order".into());}
        if *left==0{unresolved=true;break;}
        *left-=1;visited+=1;
        let parameter=Range::interval(start,finish);
        b.charge(18*256,c)?;
        if axes.iter().any(|edge|edge.iter().all(|vertex|{
            let side=bernstein_cell(*vertex,parameter);side.defined&&side.high< -margin
        })){
            end=finish;continue;
        }
        // Strict interior overlap of regular convex triangles follows
        // when every original edge halfplane has a strictly inside
        // opposing vertex. No approximate closest-feature choice enters.
        let midpoint=start+(finish-start)*0.5;
        if axes.iter().all(|edge|edge.iter().any(|vertex|{
            let side=bernstein_cell(*vertex,Range::exact(midpoint));side.defined&&side.low>margin
        })){
            witness=json!({"parameter":midpoint,"bothActualInteriorsOverlap":true});
            break;
        }
        if level<depth&&finish-start>min&&midpoint>start&&midpoint<finish{
            pending.push((midpoint,finish,level+1));pending.push((start,midpoint,level+1));
        }else{unresolved=true;end=finish;}
    }
    let passed=end==1.&&!unresolved&&witness.is_null();
    Ok(json!({"region":a.region,"faces":[a.ordinal,z.ordinal],"passed":passed,"inspectedCells":visited,
        "state":if passed{"proved"}else if witness.is_null(){"unresolved"}else{"violating"},"counterexample":witness}))
}

pub(super) fn verify(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let times=inputs["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: complete retained artwork times")?;
    let frames=inputs["frames"].as_array().filter(|v|v.len()==times.len()).ok_or("E_BINDING: exact retained artwork path extent")?;
    let n=frames[0]["coordinates"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual planar coordinates")?.len();
    let bounds=&program["continuous"];
    let maximum=size(&bounds["maximumIntervals"])?;let depth=size(&bounds["maximumDepth"])?;
    let min=real(&bounds["minimumParameterWidth"])?;
    let tolerance=real(&program["artworkContactTolerancePixels"])?;
    let area_floor=real(&program["artworkMinimumOrientedAreaPixelsSquared"])?;
    if maximum==0||depth==0||depth>53||!(0.<min&&min<=1.)||tolerance<=0.||area_floor<=0.{
        return Err("E_SCOPE: signed directed artwork contact tolerance and proof grant".into());
    }
    b.reserve(bytes(times.len(),1024)?)?;
    let (rows,facets)=b.with_live_scope(|b|original_rows(inputs,n,b,c))?;
    let retained=bytes(rows.capacity(),std::mem::size_of::<Row>())?.checked_add(bytes(facets.capacity(),std::mem::size_of::<Facet<'_>>())?)
        .ok_or("E_LIMIT: retained native original planar obligations")?;
    b.reserve(retained)?;
    for row in &rows{
        let source=super::held(&row.source,b,c)?;
        b.reserve(source.checked_add(bytes(row.coefficients.len(),112)?).ok_or("E_LIMIT: retained sparse native artwork obligation")?)?;
    }
    let pair_policy=b.with_live_scope(|b|read_pair_policy(program,&facets,b,c))?;
    if let Some(ref policy)=pair_policy{b.reserve(bytes(policy.pairs.capacity(),std::mem::size_of::<[usize;2]>())?)?;}
    let mut intervals=Vec::new();intervals.try_reserve_exact(times.len()-1)?;
    let mut all_passed=true;
    b.charge(bytes(n,2)?,c)?;
    let mut q0=vector(&frames[0]["coordinates"],n,b)?;let mut v0=vector(&frames[0]["velocity"],n,b)?;
    for i in 0..times.len()-1{
        let start=&times[i];let end=&times[i+1];
        let (_,projected)=cycle::clock_projection(start,end)?;
        let a=super::interval::rational_clock_key(cycle::rational(start)?);
        let z=super::interval::rational_clock_key(cycle::rational(end)?);
        let exact=z.sub(a);
        if !exact.defined{return Err("E_CLOCK: finite native planar interval enclosure".into());}
        let third=Range::interval(exact.low.min(projected),exact.high.max(projected)).div(Range::exact(3.));
        let cursor=b.live_bytes;
        b.charge(bytes(n,2)?,c)?;
        let q1=vector(&frames[i+1]["coordinates"],n,b)?;let v1=vector(&frames[i+1]["velocity"],n,b)?;
        b.reserve(bytes(rows.len(),1024)?)?;
        let mut obligations=Vec::new();obligations.try_reserve_exact(rows.len())?;
        let mut passed=true;let mut cells=maximum;
        for row in &rows{
            let observed=b.with_live_scope(|b|->Result<Value>{
                let g0=project(row,&q0,true,b,c)?;
                let g1=project(row,&q1,true,b,c)?;
                let r0=project(row,&v0,false,b,c)?;
                let r1=project(row,&v1,false,b,c)?;
                let (passed,gap,witness,inspected)=certify([g0,g0.add(r0.mul(third)),g1.sub(r1.mul(third)),g1],
                    |v|classify(v,tolerance,row.equal),depth,min,&mut cells,b,c)?;
                Ok(json!({"source":copy(&row.source,b,c)?,"kind":if row.equal{"equal"}else{"halfspace"},"passed":passed,
                    "state":if passed{"proved"}else if witness.is_null(){"unresolved"}else{"violating"},
                    "directedGapBoundsPixels":gap,"counterexample":witness,"inspectedCells":inspected}))
            })?;
            let retained=super::held(&observed,b,c)?;b.reserve(retained)?;
            passed&=observed["passed"]==true;obligations.push(observed);
        }
        let phase=Phase{q0:&q0,v0:&v0,q1:&q1,v1:&v1,third};
        let (mut proved,mut unresolved,mut violating)=(0,0,0);
        let mut area_low=f64::INFINITY;let mut first=Value::Null;
        for facet in &facets{
            let mut cells=maximum;
            let (ok,bounds,witness,_)=b.with_live_scope(|b|{
                let controls=area_controls(facet.points,facet.positive,&phase,b,c)?;
                certify(controls,|range|(range.defined&&range.low>area_floor,range.defined&&range.high<=area_floor),
                    depth,min,&mut cells,b,c)
            })?;
            if ok{proved+=1;area_low=area_low.min(bounds.ok_or("E_INVARIANT: proved artwork facet bound absent")?[0]);}
            else{
                if witness.is_null(){unresolved+=1;}else{violating+=1;}
                if first.is_null(){
                    b.reserve(1024)?;
                    first=json!({"region":facet.region,"face":facet.ordinal,"state":if witness.is_null(){"unresolved"}else{"violating"},
                        "counterexample":witness});
                }
            }
        }
        passed&=proved==facets.len();
        let mut pair_results=Vec::new();
        if let Some(ref policy)=pair_policy{
            b.reserve(bytes(policy.pairs.len(),std::mem::size_of::<Value>())?)?;
            pair_results.try_reserve_exact(policy.pairs.len())?;
            let mut left=maximum;
            for [a,z] in &policy.pairs{
                let a=&facets[*a];let z=&facets[*z];
                let result=if proved==facets.len(){
                    b.with_live_scope(|b|prove_separation(a,z,&phase,policy.margin,depth,min,&mut left,b,c))?
                }else{
                    json!({"region":a.region,"faces":[a.ordinal,z.ordinal],"passed":false,
                        "state":"unresolved-original-facet-regularity"})
                };
                let measured=super::held(&result,b,c)?;b.reserve(measured)?;
                passed&=result["passed"]==true;pair_results.push(result);
            }
        }
        let topology=json!({"totalFacets":facets.len(),"provedFacets":proved,"violatingFacets":violating,"unresolvedFacets":unresolved,
            "firstNonpassingFacet":first,"minimumProvedOrientedDoubleAreaPixelsSquared":area_low.is_finite().then_some(area_low),
            "nonincidentPairSeparation":pair_results,
            "scope":"oriented-regularity-and-only-the-explicitly-enrolled-same-region-nonincident-pairs"});
        all_passed&=passed;
        let record=json!({"start":start,"end":end,"obligations":obligations,"topology":topology,"passed":passed});
        // Old and new endpoints were admitted simultaneously above. The
        // predecessor pair now drops, and the successor pair occupies its
        // same charged extent on the next interval.
        q0=q1;v0=v1;b.live_bytes=cursor;
        let retained=super::held(&record,b,c)?;b.reserve(retained)?;
        intervals.push(record);
    }
    Ok(json!({"intervals":intervals,"passed":all_passed,"tolerance":tolerance,
        "comparison":"independent-directed-bernstein-hulls-of-actual-planar-hermite-contact",
        "scope":"all-source-static-artwork-attachments-and-directed-contacts",
        "sampledPredicateSubstitution":false,"physicalModelValidity":"not-established-by-planar-contact-algebra"}))
}

#[cfg(test)]
mod future_fixtures{
    use super::*;
    #[test]
    fn complete_directed_planar_contact_finds_penetration_between_passing_output_frames(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let program=json!({"continuous":{"maximumIntervals":64,"maximumDepth":12,"minimumParameterWidth":0.00001},"artworkContactTolerancePixels":0.001,"artworkMinimumOrientedAreaPixelsSquared":0.001});
        let mut inputs=json!({"times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1}],
            "frames":[{"coordinates":[0.125,0.,1.125,0.,0.125,1.],"velocity":[-1.,0.,-1.,0.,-1.,0.]},
                {"coordinates":[0.125,0.,1.125,0.,0.125,1.],"velocity":[1.,0.,1.,0.,1.,0.]}],
            "regions":[{"id":"panel","positions":[[0.125,0.],[1.125,0.],[0.125,1.]],"anchors":[],"faces":[[0,1,2]]}],
            "contacts":[{"id":"shut-panel","kind":"halfspace","left":{"region":"panel","points":[{"point":0,"weight":1.}]},
                "right":null,"normal":[1.,0.],"offset":[0.,0.]}]});
        let result=verify(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(result["passed"],false);
        assert_eq!(result["intervals"][0]["obligations"][0]["state"],"violating");
        inputs["frames"][0]["velocity"]=json!([1.,0.,1.,0.,1.,0.]);
        inputs["frames"][1]["velocity"]=json!([-1.,0.,-1.,0.,-1.,0.]);
        assert_eq!(verify(&program,&inputs,&mut b,&c).unwrap()["passed"],true);
        inputs["contacts"][0]["left"]["points"][0]["point"]=json!(3);
        assert!(verify(&program,&inputs,&mut b,&c).is_err());
    }
    #[test]
    fn native_planar_facet_cannot_fold_between_two_valid_sampled_triangles(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let program=json!({"continuous":{"maximumIntervals":64,"maximumDepth":12,"minimumParameterWidth":0.00001},
            "artworkContactTolerancePixels":0.001,"artworkMinimumOrientedAreaPixelsSquared":0.001});
        let inputs=json!({"times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1}],
            "frames":[{"coordinates":[0.,0.,1.,0.,0.,1.],"velocity":[0.,0.,0.,0.,0.,-8.]},
                {"coordinates":[0.,0.,1.,0.,0.,1.],"velocity":[0.,0.,0.,0.,0.,8.]}],
            "regions":[{"id":"leaf","positions":[[0.,0.],[1.,0.],[0.,1.]],"anchors":[],"faces":[[0,1,2]]}],
            "contacts":[]});
        let result=verify(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(result["passed"],false);
        assert_eq!(result["intervals"][0]["topology"]["violatingFacets"],1);
        assert_eq!(result["intervals"][0]["topology"]["firstNonpassingFacet"]["region"],"leaf");
    }

    #[test]
    fn strict_signed_original_planar_pair_detects_hidden_intersection_between_regular_facets(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let program=json!({"continuous":{"maximumIntervals":64,"maximumDepth":12,"minimumParameterWidth":0.00001},
            "artworkContactTolerancePixels":0.001,"artworkMinimumOrientedAreaPixelsSquared":0.001,
            "artworkPlanarPairSeparation":{"schema":"asterion.native-planar-nonincident-separation/1","orientedClearancePixelsSquared":0.,
                "pairs":[{"region":"leaf","faces":[0,1]}]}});
        let q=[0.,0.,1.,0.,0.,1.,2.,0.,3.,0.,2.,1.];
        let v=[0.,0.,0.,0.,0.,0.,-6.,0.,-6.,0.,-6.,0.];
        let mut input=json!({"times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1}],
            "frames":[{"coordinates":q,"velocity":v},{"coordinates":q,"velocity":v.map(|x|-x)}],
            "regions":[{"id":"leaf","positions":[[0.,0.],[1.,0.],[0.,1.],[2.,0.],[3.,0.],[2.,1.]],"anchors":[],"faces":[[0,1,2],[3,4,5]]}],
            "contacts":[]});
        let result=verify(&program,&input,&mut b,&c).unwrap();
        assert_eq!(result["passed"],false);
        assert_eq!(result["intervals"][0]["topology"]["provedFacets"],2);
        assert_eq!(result["intervals"][0]["topology"]["nonincidentPairSeparation"][0]["state"],"violating");
        input["frames"][0]["velocity"]=json!(vec![0.;12]);
        input["frames"][1]["velocity"]=json!(vec![0.;12]);
        assert_eq!(verify(&program,&input,&mut b,&c).unwrap()["passed"],true);
    }

}

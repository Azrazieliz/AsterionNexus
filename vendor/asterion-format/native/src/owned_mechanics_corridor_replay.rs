//! Independent whole-period ballistic reflection proof for a finite
//! one-coordinate corridor. Representative event clocks are observed
//! separately from the exact physical reflection schedule.
use super::*;

struct Stop<'a>{
    request:&'a Value,
    pair:&'a Value,
    coordinate:f64,
}
struct Face<'a>{
    source:&'a Value,
    height:RationalGap,
    radius:f64,
}
fn scalar(row:&Value)->Result<f64>{
    let values=row.as_array().filter(|v|v.len()==1).ok_or("E_SCOPE: one physical corridor coordinate")?;
    real(&values[0])
}
fn exact_coordinate(value:&Fraction)->Result<f64>{
    let range=ratio(value)?;
    let dyadic=BigInt::from(1u8)<<1074usize;
    [range.low+0.5*(range.high-range.low),range.low,range.high].into_iter().find(|f|
        f.is_finite()&&dyadic_scaled(*f)*&value.1==&value.0*&dyadic)
        .ok_or_else(||"E_SCOPE: exact physical corridor endpoint lacks a binary64 coordinate".into())
}
fn physical_geometry<'a>(definition:&'a Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<[Stop<'a>;2]>{
    let source=&definition["collisionGeometry"];
    let rows=source["triangles"].as_array().filter(|v|v.len()==3).ok_or("E_SCOPE: three actual finite corridor triangles")?;
    let vertices=source["vertices"].as_array().filter(|v|v.len()==9).ok_or("E_SCOPE: nine exclusive finite corridor triangle vertices")?;
    let constraints=definition["constraints"].as_array().filter(|v|v.len()==2).ok_or("E_SCOPE: two physical corridor relations")?;
    let law=&definition["discoverContactImpact"];
    let contacts=law["contacts"].as_array().filter(|v|v.len()==2).ok_or("E_SCOPE: two authored elastic corridor laws")?;
    if source["schema"]!="asterion.mechanical-collision-geometry/1"||source["frame"]!="world"||source["positionUnit"]!="m"
        ||!stationary_open_sheet_roster(source,b,c)?||
        law["schema"]!="asterion.native-initial-frictionless-impact-manifold/1"||
        contacts[0]["constraint"]==contacts[1]["constraint"]{
        return Err("E_SCOPE: unique finite elastic physical corridor authority".into());
    }
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    let state=json!({"coordinates":[0.],"velocity":[1.]});
    let polynomial=|expr:&Value,b:&mut Budget| {
        let mut visited=0;
        rational_gap(expr,&state,&[0.],&[],[1,1],None,limits,1,0,&mut visited,b,c)
    };
    let mut used=[false;9];let mut faces=Vec::with_capacity(3);
    for row in rows{
        b.charge(192,c)?;
        let indices=row["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_SCOPE: exact signed finite corridor triangle indices")?;
        let radius=real(&row["thickness"])?;
        if radius<0.||row["source"].is_null()||faces.iter().any(|face:&Face|*face.source==row["source"]){
            return Err("E_BINDING: unique finite corridor triangle and nonnegative thickness".into());
        }
        let mut height=None;
        for index in indices{
            let i=size(index)?;
            let slot=used.get_mut(i).ok_or("E_BINDING: corridor triangle vertex outside exact roster")?;
            if *slot{return Err("E_SCOPE: physical corridor requires exclusive primitive vertices".into());}
            *slot=true;
            let xyz=vertices[i]["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual finite corridor vertex")?;
            for axis in &xyz[..2]{
                b.with_live_scope(|b|->Result<()>{
                    if degree(&polynomial(axis,b)?.numerators)!=0{
                        return Err("E_SCOPE: physical corridor requires stationary tangential geometry".into());
                    }
                    Ok(())
                })?;
            }
            if let Some(expected)=&height{
                let expected:&RationalGap=expected;
                b.with_live_scope(|b|->Result<()>{
                    let z=polynomial(&xyz[2],b)?;
                    if (0..2).any(|k|&z.numerators[k]*&expected.denominator!=&expected.numerators[k]*&z.denominator){
                        return Err("E_SCOPE: physical corridor requires horizontal rigid faces".into());
                    }
                    Ok(())
                })?;
            }else{height=Some(polynomial(&xyz[2],b)?);}
        }
        faces.push(Face{source:&row["source"],height:height.ok_or("E_BINDING: complete finite corridor triangle height")?,radius});
    }
    let moving:Vec<_>=faces.iter().enumerate().filter(|(_,face)|degree(&face.height.numerators)==1).map(|(i,_)|i).collect();
    if moving.len()!=1{return Err("E_SCOPE: one translating physical face between two stationary finite stops".into());}
    let mut lower=None;let mut upper=None;let mut fixed=[None,None];
    let dyadic=BigInt::from(1u8)<<1074usize;
    for (i,request) in contacts.iter().enumerate(){
        let relation=constraints.iter().find(|row|row["id"]==request["constraint"]).ok_or("E_BINDING: actual corridor impact relation")?;
        let pair=&relation["friction"]["geometryBinding"];
        if real(&request["restitution"])?!=1.||relation["kind"]!="nonnegative"||real(&relation["compliance"])?!=0.
            ||real(&relation["friction"]["coefficient"])?!=0.||
            !super::super::super::friction::independently_admits_boundary(relation,source,b,c)?{
            return Err("E_SCOPE: independently admitted rigid frictionless elastic finite stops".into());
        }
        let left=faces.iter().position(|face|*face.source==pair["first"]).ok_or("E_BINDING: first finite corridor face")?;
        let right=faces.iter().position(|face|*face.source==pair["second"]).ok_or("E_BINDING: second finite corridor face")?;
        if left==right||left!=moving[0]&&right!=moving[0]{
            return Err("E_SCOPE: each stop must bind the same translating face to a distinct stationary triangle".into());
        }
        fixed[i]=Some(if left==moving[0]{right}else{left});
        let signed=polynomial(&relation["expression"],b)?;
        let clone_polynomial=|face:&Face|RationalGap::new(face.height.numerators.clone(),face.height.denominator.clone());
        let mut geometric=clone_polynomial(&faces[left]);
        geometric.add(clone_polynomial(&faces[right]),true,b,c)?;
        geometric.add(RationalGap::sparse([(0,dyadic_scaled(faces[left].radius)+dyadic_scaled(faces[right].radius))],dyadic.clone()),true,b,c)?;
        if (0..2).any(|k|&signed.numerators[k]*&geometric.denominator!=&geometric.numerators[k]*&signed.denominator){
            return Err("E_EVIDENCE: authored stop is not the independent finite horizontal separation including both thicknesses".into());
        }
        let slope=&geometric.numerators[1];
        let (root,is_lower)=match slope.sign(){
            Sign::Plus=>((-&geometric.numerators[0],slope.clone()),true),
            Sign::Minus=>((geometric.numerators[0].clone(),-slope),false),
            _=>return Err("E_SCOPE: physical corridor stop lacks a moving face approach".into()),
        };
        let stop=Stop{request,pair,coordinate:exact_coordinate(&root)?};
        let slot=if is_lower{&mut lower}else{&mut upper};
        if slot.replace(stop).is_some(){return Err("E_SCOPE: two finite stops must oppose on opposite sides of the coordinate".into());}
    }
    let lower=lower.ok_or("E_BINDING: physical lower coordinate stop")?;
    let upper=upper.ok_or("E_BINDING: physical upper coordinate stop")?;
    if lower.coordinate>=upper.coordinate||fixed[0]==fixed[1]{
        return Err("E_EVIDENCE: physical corridor lacks strictly open clearance and two distinct fixed surfaces".into());
    }
    // Each gap is the vertical separation minus both radii, with opposite
    // derivative. In the nonempty intersection the sum of those two
    // strictly positive clearances plus twice the moving radius is the
    // clearance between the stationary triangles. Thus all three pairs
    // are physically separated except the selected stop at impact.
    Ok([lower,upper])
}
fn reduced(value:Fraction,b:&mut Budget,c:&AtomicBool)->Result<Fraction>{
    let (a,z)=if value.1.sign()==Sign::Minus{(-value.0,-value.1)}else{value};
    if z.sign()!=Sign::Plus||a.bits()>4096||z.bits()>4096{
        return Err("E_LIMIT: exact corridor time rational extent".into());
    }
    let gcd=coefficient_gcd(a.clone(),z.clone(),b,c)?;
    Ok((a/&gcd,z/gcd))
}
fn plus(a:&Fraction,z:&Fraction,b:&mut Budget,c:&AtomicBool)->Result<Fraction>{
    reduced((&a.0*&z.1+&z.0*&a.1,&a.1*&z.1),b,c)
}
struct Reflection{wall:usize,at:Fraction,incoming:f64}

fn next_reflection(at:&Fraction,q:f64,v:f64,a:f64,walls:&[Stop;2],b:&mut Budget,c:&AtomicBool)->Result<Reflection>{
    b.charge(2048,c)?;
    let q=dyadic_scaled(q);let speed=dyadic_scaled(v);let acceleration=dyadic_scaled(a);
    let scale=BigInt::from(1u8)<<1074usize;
    let zero=(BigInt::from(0),BigInt::from(1));
    let mut first:Option<Reflection>=None;
    for (side,wall) in walls.iter().enumerate(){
        let toward=if side==0{v<0.}else{v>0.};
        let displacement=dyadic_scaled(wall.coordinate)-&q;
        let (elapsed,incoming)=if a==0.{
            if !toward{continue;}
            (reduced((displacement,speed.clone()),b,c)?,v)
        }else{
            // The oppositely signed root is the outward branch and is not
            // an impact. Moving away with acceleration away cannot return.
            if !toward&&(side==0&&a>0.||side==1&&a<0.){continue;}
            let discriminant=&speed*&speed+BigInt::from(2u8)*&acceleration*displacement;
            if discriminant.sign()==Sign::Minus{continue;}
            if discriminant.sign()==Sign::NoSign{
                let tangent=reduced((-&speed,acceleration.clone()),b,c)?;
                if order(&tangent,&zero).is_gt(){
                    return Err("E_SCOPE: tangential physical wall touch needs its own independent periodic contact proof".into());
                }
                continue;
            }
            let magnitude=exact_nonnegative_sqrt(&discriminant,b,c)?;
            if &magnitude*&magnitude!=discriminant{
                return Err("E_SCOPE: exact physical corridor proof requires rational reflection times and representable wall speeds".into());
            }
            let signed=if side==0{-magnitude}else{magnitude};
            let elapsed=reduced((&signed-&speed,acceleration.clone()),b,c)?;
            if !order(&elapsed,&zero).is_gt(){continue;}
            let incoming=exact_coordinate(&(signed,scale.clone()))?;
            (elapsed,incoming)
        };
        if !order(&elapsed,&zero).is_gt(){continue;}
        let candidate=plus(at,&elapsed,b,c)?;
        if let Some(prior)=&first{
            match order(&candidate,&prior.at){
                std::cmp::Ordering::Greater=>continue,
                std::cmp::Ordering::Equal=>return Err("E_EVIDENCE: exact physical corridor walls cannot share an inward event".into()),
                _=>(),
            }
        }
        first=Some(Reflection{wall:side,at:candidate,incoming});
    }
    first.ok_or_else(||"E_EVIDENCE: no next inward physical reflection from an admitted ballistic corridor phase".into())
}

fn physical_phase(at:&Fraction,q:f64,v:f64,a:f64,time:&Fraction)->(Fraction,Fraction){
    let elapsed=subtract(time,at);
    let dyadic=BigInt::from(1u8)<<1074usize;
    let two=BigInt::from(2u8);
    let v=dyadic_scaled(v);let a=dyadic_scaled(a);
    let d2=&elapsed.1*&elapsed.1;
    let coordinate=&two*dyadic_scaled(q)*&d2+&two*&v*&elapsed.0*&elapsed.1+&a*&elapsed.0*&elapsed.0;
    let velocity=v*&elapsed.1+a*elapsed.0;
    ((coordinate,&two*&dyadic*d2),(velocity,dyadic*elapsed.1))
}

pub(super) fn verify(program:&Value,definitions:&[Value],initial:&[f64],history:&[Value],
    policy:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if initial.len()!=2||initial[1]==0.||definitions.is_empty()||history.len()!=definitions.len(){
        return Err("E_SCOPE: moving scalar physical phase and complete finite corridor replay windows".into());
    }
    let owner=definitions.iter().find(|window|window["discoverContactImpact"]["schema"]=="asterion.native-initial-frictionless-impact-manifold/1")
        .ok_or("E_SCOPE: signed two-stop physical corridor law")?;
    let law=&owner["discoverContactImpact"];
    let inverse=scalar(&owner["inverseMass"]["diagonal"])?;let force=scalar(&owner["forces"])?;
    let a=inverse*force;
    let dyadic=BigInt::from(1u8)<<1074usize;
    if inverse<=0.||!a.is_finite()||dyadic_scaled(a)*&dyadic!=dyadic_scaled(inverse)*dyadic_scaled(force){
        return Err("E_SCOPE: exact constant-force independent scalar physical corridor inertia".into());
    }
    b.reserve(262144)?;
    let walls=physical_geometry(owner,program,b,c)?;
    let start=cycle::rational(&definitions[0]["clock"]["start"])?;
    let finish=cycle::rational(&definitions[definitions.len()-1]["clock"]["end"])?;
    let origin=fraction(start);let period=subtract(&fraction(finish),&origin);
    let zero=(BigInt::from(0),BigInt::from(1));
    let ex=Range::exact;
    if !(walls[0].coordinate<initial[0]&&initial[0]<walls[1].coordinate){
        return Err("E_EVIDENCE: no initial or seam impulse and positive open physical clearance required".into());
    }
    let lane=ReferenceLane{anchor:0,slope:vec![1.],acceleration:vec![a],hit_coordinate:0.,gap_slope:zero.clone()};
    let absolute_origin=ratio(&origin)?;
    let mut actual_cursor=start;let mut physical_cursor=zero.clone();let mut last_hit=zero;
    let [mut q,mut v]=[initial[0],initial[1]];
    let mut maximum=[0f64;4];let mut total=0usize;let mut hits=0usize;let mut bounded=0usize;
    let mut first_hit=None;let mut last_stop:Option<&Value>=None;
    for (window,frame) in definitions.iter().zip(history){
        b.charge(256,c)?;
        if window["clock"]["units"]!="s"||window["coordinateUnits"]!=json!(["m"])||window["forceUnits"]!=json!(["N"])
            ||real(&window["damping"])?!=0.||window["trajectory"]["interpolation"]!="cubic-hermite"
            ||["forceExpressions","potentialExpression","massMatrix","viscousMetric","initialContactImpact","contactImpactBoundary"]
                .into_iter().any(|key|optional(window,key).is_some())
            ||window["controlReceipts"].as_array().is_some_and(|v|!v.is_empty())
            ||optional(window,"discoverContactImpact").is_some_and(|candidate|candidate!=law){
            return Err("E_SCOPE: steady-force same-law authored corridor windows only".into());
        }
        for key in ["collisionGeometry","constraints","inverseMass","forces"]{
            super::super::super::held(&window[key],b,c)?;
            if window[key]!=owner[key]{return Err("E_SCOPE: physical corridor changes finite geometry or signed dynamic law".into());}
        }
        let window_start=cycle::rational(&window["clock"]["start"])?;
        let window_end=cycle::rational(&window["clock"]["end"])?;
        if window_start!=actual_cursor||!window_start.compare(&window_end)?.is_lt(){
            return Err("E_BINDING: actual authored corridor clock windows are not an exact partition".into());
        }
        let cells=replay_cells(frame)?;
        let mut prior=None;
        for (index,cell) in cells.iter().enumerate(){
            b.charge(512,c)?;
            let integration=&cell["integration"];
            let clock=&integration["sourceClock"];
            let start=cycle::rational(&clock["start"])?;
            let end=cycle::rational(&clock["end"])?;
            let proof=&cell["continuousVerification"];
            super::super::super::held(&proof["geometry"]["geometry"],b,c)?;
            if clock["units"]!="s"||start!=actual_cursor||!start.compare(&end)?.is_lt()||end.compare(&window_end)?.is_gt()
                ||proof["geometry"]["geometry"]!=owner["collisionGeometry"]||proof["path"]["sourceClock"]!=*clock
                ||cell["forceVerification"]["state"]!="converged"||optional(integration,"terminalContactImpact").is_some(){
                return Err("E_BINDING: actual corridor replay loses a complete same-law finite flight or has an unpropagated terminal impulse".into());
            }
            let incoming=optional(integration,"initialContactImpact");
            if let Some(previous)=prior.take(){
                let previous:&Value=previous;
                let old=&previous["integration"];
                let impulse=incoming.ok_or("E_BINDING: missing actual outgoing physical corridor impulse")?;
                if impulse["state"]!="independently-observed-native-initial-normal-impulse"
                    ||impulse["trajectoryStartsWithPostImpactState"]!=true||impulse["originalClock"]!=clock["start"]
                    ||impulse["signedConstraint"]!=*last_stop.ok_or("E_INVARIANT: expected actual prior physical wall")?
                    ||impulse["originalVelocity"]!=previous["continuousVerification"]["path"]["endVelocity"]
                    ||impulse["actualPostImpactVelocity"]!=proof["path"]["startVelocity"]
                    ||previous["continuousVerification"]["path"]["endCoordinates"]!=proof["path"]["startCoordinates"]{
                    return Err("E_BINDING: actual replay does not apply the resolved alternating physical wall impulse".into());
                }
                if let Some(local)=optional(old,"boundedInwardEvent"){
                    if integration["incomingBoundedInwardEvent"]!=*local||local["representativeImpulse"]!=*impulse
                        ||local["executionClock"]!=clock["start"]||integration["discoveredImpactExecutionClock"]!=clock["start"]{
                        return Err("E_BINDING: changing the executed local bounded corridor jump is prohibited".into());
                    }
                }else if integration["discoveredImpactClock"]!=clock["start"]||optional(integration,"incomingBoundedInwardEvent").is_some(){
                    return Err("E_BINDING: exact local corridor event loses the actual discovered clock".into());
                }
            }else if incoming.is_some()||optional(integration,"incomingBoundedInwardEvent").is_some(){
                return Err("E_SCOPE: unexpected simultaneous or entry impulse in physical corridor replay".into());
            }
            let next=next_reflection(&last_hit,q,v,a,&walls,b,c)?;
            let stop=&walls[next.wall];
            let hit=next.at;
            let nominal=subtract(&fraction(end),&origin);
            let event=index+1<cells.len();
            let physical_end=if event{
                let next=&cells[index+1]["integration"]["initialContactImpact"];
                if integration["discoveredImpactSourceClock"]!=*clock
                    ||next["signedConstraint"]!=stop.request["constraint"]||real(&next["restitution"])?!=1.
                    ||next["actualTrianglePair"]["first"]!=stop.pair["first"]||next["actualTrianglePair"]["second"]!=stop.pair["second"]{
                    return Err("E_BINDING: replay jump is not the independently reconstructed next physical finite wall".into());
                }
                if let Some(local)=optional(integration,"boundedInwardEvent"){
                    if local["schema"]!="asterion.native-executed-bounded-inward-event/1"||
                        local["incomingContinuousCollisionAndConstraintProof"]!=true||local["executionClockIsPhysicalRoot"]!=false||
                        local["executionClock"]!=clock["end"]||
                        scalar(&local["physicalRoot"]["exactGeometryCoordinates"])?!=stop.coordinate||
                        local["competingPhysicalRootOrder"]["selectedConstraint"]!=stop.request["constraint"]||
                        local["competingPhysicalRootOrder"]["otherRelationExcludedAtAndBeforeSelectedRoot"]!=true{
                        return Err("E_BINDING: bounded local finite corridor event lacks independent competing-law ordering".into());
                    }
                    bounded=bounded.checked_add(1).ok_or("E_LIMIT: bounded corridor impact count")?;
                }
                maximum[3]=maximum[3].max(bound(ratio(&subtract(&hit,&nominal))?,policy.clock,
                    "global repeated corridor reflection clock")?);
                hit
            }else{
                if optional(integration,"boundedInwardEvent").is_some()||!order(&nominal,&hit).is_lt(){
                    return Err("E_EVIDENCE: an expected physical corridor impact was skipped or lies at an unsupported window seam".into());
                }
                nominal
            };
            if !order(&physical_cursor,&physical_end).is_lt(){
                return Err("E_EVIDENCE: actual physical corridor replay reverses its independent event chronology".into());
            }
            let left=physical_phase(&last_hit,q,v,a,&physical_cursor);
            let (left_q,left_v)=(ratio(&left.0)?,ratio(&left.1)?);
            let (right_q,right_v)=if event{(ex(stop.coordinate),ex(next.incoming))}
                else{
                    let right=physical_phase(&last_hit,q,v,a,&physical_end);
                    (ratio(&right.0)?,ratio(&right.1)?)
                };
            let values=certify_cell(cell,[left_q.sub(ex(initial[0])),left_v,right_q.sub(ex(initial[0])),right_v,
                ratio(&subtract(&physical_end,&physical_cursor))?],absolute_origin.add(ratio(&physical_cursor)?),
                initial,&lane,policy,b,c)?;
            for k in 0..4{maximum[k]=maximum[k].max(values[k]);}
            if event{
                hits=hits.checked_add(1).ok_or("E_LIMIT: actual physical corridor reflections")?;
                if first_hit.is_none(){first_hit=Some(wire(&physical_end));}
                last_hit=physical_end.clone();q=stop.coordinate;v=-next.incoming;
                last_stop=Some(&stop.request["constraint"]);
                prior=Some(cell);
            }
            actual_cursor=end;physical_cursor=physical_end;
            total=total.checked_add(1).ok_or("E_LIMIT: actual full corridor replay flight count")?;
        }
        if actual_cursor!=window_end||prior.is_some(){
            return Err("E_BINDING: missing final authored corridor flight".into());
        }
    }
    let (endpoint,velocity)=physical_phase(&last_hit,q,v,a,&period);
    if hits<2||endpoint.0*&dyadic!=dyadic_scaled(initial[0])*endpoint.1
        ||velocity.0*&dyadic!=dyadic_scaled(initial[1])*velocity.1
        ||actual_cursor!=finish||!order(&physical_cursor,&period).is_eq(){
        return Err("E_EVIDENCE: independent exact physical corridor phase does not return over the authored period".into());
    }
    Ok(json!({"schema":"asterion.native-physical-hybrid-replay-proof/1","state":"proved",
        "physicalPhaseReturnsExactly":true,"physicalAdditionalContactExcluded":true,"nonAccumulatingPhysicalSeam":true,
        "verifiedCells":total,"verifiedAuthoredWindows":definitions.len(),"physicalReflectionCount":hits,"boundedLocalReflectionCount":bounded,
        "firstPhysicalReflectionTimeAfterOrigin":first_hit,"lastPhysicalReflectionTimeAfterOrigin":wire(&last_hit),
        "maximumEventAlignedClockErrorSeconds":maximum[3],"maximumWholeReplayPositionErrorMetres":maximum[0],
        "maximumWholeReplayVelocityErrorMetresPerSecond":maximum[1],
        "maximumWholeReplayAccelerationErrorMetresPerSecondSquared":maximum[2],
        "exactConstantAccelerationMetresPerSecondSquared":a,
        "scope":"independent elastic constant-force ballistic reflections within three finite rigid horizontal faces"}))
}

#[cfg(test)]
mod deferred{
    use super::*;
    fn fixture(ceiling:f64,phase:[f64;2],force:f64)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let k=|v:f64|json!({"op":"constant","value":v});
        let q=json!({"op":"coordinate","index":0});
        let xy=[[0.,0.],[2.,0.],[0.,2.]];
        let names=["floor","moving","ceiling"];
        let faces=[k(0.),q,k(ceiling)].map(|z|xy.map(|p|[k(p[0]),k(p[1]),z.clone()]));
        let body=|i:usize|json!({"component":names[i],"triangle":0});
        let weights=[0.25,0.25,0.5];
        let anchor=|i:usize,j:usize|e("add",(0..3).map(|p|e("mul",vec![k(weights[p]),faces[i][p][j].clone()])).collect());
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":faces.iter().flatten().enumerate().map(|(i,p)|json!({"id":format!("vertex-{i}"),"position":p,
                "source":{"component":names[i/3],"vertex":i%3}})).collect::<Vec<_>>(),
            "surfacePhysics":{"floor":{"domain":"surface","thickness":0.75},"moving":{"domain":"surface","thickness":0.25},
                "ceiling":{"domain":"surface","thickness":0.75}},
            "triangles":(0..3).map(|i|json!({"id":names[i],"source":body(i),"vertices":[3*i,3*i+1,3*i+2],
                "thickness":if i==1{0.25}else{0.75}})).collect::<Vec<_>>()});
        let relation=|id:&str,first:usize,second:usize|{
            let edge=|i:usize,j:usize|e("sub",vec![faces[second][i][j].clone(),faces[second][0][j].clone()]);
            let cross=(0..3).map(|j|{
                let (a,z)=((j+1)%3,(j+2)%3);
                e("sub",vec![e("mul",vec![edge(1,a),edge(2,z)]),e("mul",vec![edge(1,z),edge(2,a)])])
            }).collect::<Vec<_>>();
            let norm=e("sqrt",vec![e("add",cross.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
            let normal=cross.iter().map(|v|e("div",vec![v.clone(),norm.clone()])).collect::<Vec<_>>();
            let offset=(0..3).map(|j|e("sub",vec![anchor(first,j),anchor(second,j)])).collect::<Vec<_>>();
            let dot=|dir:&[Value]|e("add",(0..3).map(|j|e("mul",vec![dir[j].clone(),offset[j].clone()])).collect());
            let tangents=[[k(1.),k(0.),k(0.)],[k(0.),k(1.),k(0.)]];
            let tangent_law=tangents.iter().map(|row|dot(row)).collect::<Vec<_>>();
            json!({"id":id,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
                "expression":e("add",vec![dot(&normal),k(-1.)]),
                "friction":{"coefficient":0.,"normalOffset":k(-1.),"normalVector":normal,"relativeDisplacement":offset,
                    "basisVectors":tangents,"expressions":tangent_law,"basis":"orthonormal-material-displacement",
                    "unit":"m","frame":"world-contact-tangents","compliance":0.,"residualScale":1.,"multiplierScale":1.,
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":body(first),"second":body(second),
                        "anchors":{"first":{"component":names[first],"triangle":0,"barycentric":weights},
                            "second":{"component":names[second],"triangle":0,"barycentric":weights}}}}})
        };
        let input=json!({"constraints":[relation("lower",1,0),relation("upper",2,1)],"collisionGeometry":geometry,
            "state":{"coordinates":[phase[0]],"velocity":[phase[1]]},"coordinateUnits":["m"],"forceUnits":["N"],"forces":[force],
            "inverseMass":{"diagonal":[1.]},"damping":0.,"time":0.25,"dt":2.,
            "trajectory":{"interpolation":"cubic-hermite"},
            "clock":{"start":{"numerator":1000000000000000001i64,"denominator":4000000000000000001u64},
                "end":{"numerator":9000000000000000003i64,"denominator":4000000000000000001u64},"units":"s"},
            "discoverContactImpact":{"schema":"asterion.native-initial-frictionless-impact-manifold/1",
                "contacts":[{"constraint":"lower","restitution":1.},{"constraint":"upper","restitution":1.}],
                "maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":2048,"maximumExpressionDepth":32,"maximumIterations":8,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":16,"multiplierTolerance":1e-9},
            "shooting":{"allowBoundedInwardEventCycle":true},
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0001,"scaledTolerance":1e-8,
                "allowConstantForceBallisticDiscovery":true,"allowPolynomialContactDiscovery":true,
                "maximumContactIsolationDepth":40,"maximumContactIsolationCells":256,"maximumImpactWorkResidualJoules":1e-8,
                "boundedInwardEventExecution":{"schema":"asterion.native-bounded-inward-event-execution/1",
                    "maximumClockErrorSeconds":1e-10,"maximumPositionErrorMetres":1e-10,
                    "maximumVelocityErrorMetresPerSecond":1e-9,"maximumFlightAccelerationErrorMetresPerSecondSquared":1e-8}},
            "collision":{"allowBoundSurfaceContact":true,"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0001,
                "maximumVertices":16,"maximumTriangles":8,"leafTriangles":2,"maximumPairs":32,"maximumCoverageCells":64}});
        (input,program)
    }
    #[test]
    fn actual_bounded_first_and_exact_local_second_reflection_close_the_independent_physical_period()->Result<()>{
        let (input,program)=fixture(5.,[3.,-3.],0.);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let frame=super::super::super::super::execute(&program,&input,&mut b,&c)?;
        let proof=verify_cycle(&program,std::slice::from_ref(&input),&[3.,-3.],std::slice::from_ref(&frame),&mut b,&c)?;
        assert_eq!(proof["verifiedCells"],3);
        assert_eq!(proof["physicalReflectionCount"],2);
        assert_eq!(proof["boundedLocalReflectionCount"],1);
        assert_eq!(proof["physicalPhaseReturnsExactly"],true);
        let fraction=&proof["lastPhysicalReflectionTimeAfterOrigin"];
        assert_eq!(fraction["numerator"].as_str().unwrap().parse::<BigInt>()?*3u8,
            fraction["denominator"].as_str().unwrap().parse::<BigInt>()?*5u8);
        let mut malformed=frame.clone();
        malformed["segmentFrames"][2]["integration"]["initialContactImpact"]["signedConstraint"]=json!("lower");
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[3.,-3.],&[malformed],&mut b,&c).is_err());
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[3.001,-3.],&[frame],&mut b,&c).is_err());
        Ok(())
    }
    #[test]
    fn actual_nonzero_force_replay_proves_two_physical_wall_speeds_and_exact_period()->Result<()>{
        // q=2, v=-2.5, a=3, stops q=1 and q=3. The independently
        // physical wall speeds are -0.5 then +3.5. Physical event
        // offsets are 2/3 and 5/3 even though the second local quadratic
        // generally becomes irrational after the first clock correction.
        let (input,program)=fixture(4.,[2.,-2.5],3.);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let frame=super::super::super::super::execute(&program,&input,&mut b,&c)?;
        let proof=verify_cycle(&program,std::slice::from_ref(&input),&[2.,-2.5],std::slice::from_ref(&frame),&mut b,&c)?;
        assert_eq!(proof["verifiedCells"],3);
        assert_eq!(proof["physicalReflectionCount"],2);
        assert_eq!(proof["boundedLocalReflectionCount"],2);
        assert_eq!(proof["exactConstantAccelerationMetresPerSecondSquared"],3.);
        assert_eq!(proof["physicalPhaseReturnsExactly"],true);
        let fraction=&proof["lastPhysicalReflectionTimeAfterOrigin"];
        assert_eq!(fraction["numerator"].as_str().unwrap().parse::<BigInt>()?*3u8,
            fraction["denominator"].as_str().unwrap().parse::<BigInt>()?*5u8);
        let mut altered=frame.clone();
        altered["segmentFrames"][2]["continuousVerification"]["path"]["startVelocity"]=json!([-3.4]);
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[2.,-2.5],&[altered],&mut b,&c).is_err());
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[2.,-2.499],&[frame],&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_affine_time_flight_selects_unique_irrational_event_from_two_finite_stop_laws()->Result<()>{
        let (mut input,mut program)=fixture(5.,[1.5,0.],0.);
        input["clock"]=json!({"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1},"units":"s"});
        input["time"]=json!(0.);input["dt"]=json!(1.);
        input["stateScale"]=json!([1.,1.]);input["forceScale"]=json!([1.]);
        input["inverseMass"]["diagonal"]=json!([0.5]);
        input["forceExpressions"]=json!([{"op":"mul","args":[-12.,{"op":"time"}]}]);
        program["continuous"]["allowAffineTimeForceIntegration"]=json!(true);
        program["continuous"]["maximumAffineAccelerationErrorMetresPerSecondSquared"]=json!(1e-8);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let frame=super::super::super::super::execute(&program,&input,&mut b,&c)?;
        let frames=frame["segmentFrames"].as_array().ok_or("actual multi-law timed finite collision replay")?;
        assert_eq!(frames.len(),2);
        let incoming=&frames[0]["integration"]["boundedInwardEvent"];
        let order=&incoming["competingPhysicalRootOrder"];
        assert_eq!(incoming["physicalForceLaw"],"exact-authored-affine-time-diagonal-force");
        assert_eq!(order["selectedConstraint"],"lower");
        assert_eq!(order["excludedConstraint"],"upper");
        assert_eq!(order["otherRelation"]["state"],"no-inward-crossing-in-full-source-window");
        assert_eq!(frames[1]["integration"]["initialContactImpact"]["signedConstraint"],"lower");
        assert_eq!(frames[1]["integration"]["initialContactImpact"],incoming["representativeImpulse"]);
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[1.5,0.],std::slice::from_ref(&frame),&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_affine_time_sequence_applies_two_finite_impulses_and_reopens_force_at_each_clock()->Result<()>{
        let (mut input,mut program)=fixture(2.25,[1.125,-1.5],0.);
        input["clock"]=json!({"start":{"numerator":0,"denominator":1},"end":{"numerator":3,"denominator":8},"units":"s"});
        input["time"]=json!(0.);input["dt"]=json!(0.375);
        input["stateScale"]=json!([1.,1.]);input["forceScale"]=json!([1.]);
        input["forceExpressions"]=json!([{"op":"mul","args":[-8.,{"op":"time"}]}]);
        program["continuous"]["allowAffineTimeForceIntegration"]=json!(true);
        program["continuous"]["maximumAffineAccelerationErrorMetresPerSecondSquared"]=json!(1e-8);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<34);
        let frame=super::super::super::super::execute(&program,&input,&mut b,&c)?;
        let flights=frame["segmentFrames"].as_array().ok_or("actual multi-impact affine-time finite flights")?;
        assert_eq!(flights.len(),3);
        for (i,wall) in ["lower","upper"].into_iter().enumerate(){
            let event=&flights[i]["integration"]["boundedInwardEvent"];
            let outgoing=&flights[i+1]["integration"];
            assert_eq!(event["competingPhysicalRootOrder"]["selectedConstraint"],wall);
            assert_eq!(event["physicalJerk"],json!([-8.]));
            assert_eq!(event["representativeImpulse"],outgoing["initialContactImpact"]);
            assert_eq!(outgoing["initialContactImpact"]["signedConstraint"],wall);
            assert_eq!(outgoing["affineTimeForceObservation"]["independentSourceForceExpressionsReopened"],true);
        }
        let new_clock=flights[1]["integration"]["startTime"].as_f64().unwrap();
        let new_force=&flights[1]["integration"]["boundedInwardEvent"]["physicalAccelerationAtSourceStart"];
        assert!(new_clock>0.);
        assert_eq!(new_force,&json!([-8.*new_clock]));
        assert!(verify_cycle(&program,std::slice::from_ref(&input),&[1.125,-1.5],std::slice::from_ref(&frame),&mut b,&c).is_err());
        Ok(())
    }

}

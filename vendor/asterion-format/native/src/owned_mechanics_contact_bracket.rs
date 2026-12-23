//! Independent finite-face contact observation when an oriented polynomial
//! supplies an isolated inward zero but not a usable exact runtime key.
//! No representative state, impulse, collision exception or later flight
//! is authorized by this bracket.
use super::*;

fn zero()->RationalGap{RationalGap::sparse([],BigInt::from(1u8))}
fn constant(x:f64)->RationalGap{
    RationalGap::sparse([(0,dyadic_scaled(x))],BigInt::from(1u8)<<1074usize)
}
type Point=[RationalGap;3];

struct Domain<'a>{
    preview:&'a Value,
    acceleration:&'a[f64],
    jerk:&'a[f64],
    origin:Rational,
    limits:[usize;2],
    degree:usize,
}
impl Domain<'_>{
    fn evaluate(&self,e:&Value,b:&mut Budget,c:&AtomicBool)->Result<RationalGap>{
        let mut visited=0;
        rational_gap(e,self.preview,self.acceleration,self.jerk,[2,6],Some(self.origin),
            self.limits,self.degree,0,&mut visited,b,c)
    }
}
fn difference(a:&Point,z:&Point,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut out=a.clone();
    for i in 0..3{out[i].add(z[i].clone(),true,b,c)?;}
    Ok(out)
}
fn cross(a:&Point,z:&Point,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut out=std::array::from_fn(|_|zero());
    for (axis,dest) in out.iter_mut().enumerate(){
        let i=(axis+1)%3;let j=(axis+2)%3;
        let mut left=a[i].clone();left.multiply(z[j].clone(),degree,b,c)?;
        let mut right=a[j].clone();right.multiply(z[i].clone(),degree,b,c)?;
        left.add(right,true,b,c)?;*dest=left;
    }
    Ok(out)
}
fn dot(a:&Point,z:&Point,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<RationalGap>{
    let mut out=zero();
    for i in 0..3{
        let mut piece=a[i].clone();piece.multiply(z[i].clone(),degree,b,c)?;
        out.add(piece,false,b,c)?;
    }
    Ok(out)
}
fn vanishes_at_root(value:&Polynomial,root:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Exact pseudo-division by the original inward polynomial. A zero
    // remainder proves a common zero for the entire root set, never from
    // sampling the nominal centre of the isolating interval.
    let n=degree(root);
    if n==0{return Err("E_INVARIANT: original algebraic inward polynomial degree".into());}
    let mut remainder=value.clone();
    loop{
        let highest=degree(&remainder);
        if highest<n{return Ok(remainder.iter().all(|v|v.sign()==Sign::NoSign));}
        let leading=remainder[highest].clone();let divisor=&root[n];
        for v in &mut remainder{b.charge(1024,c)?;*v*=divisor;}
        for k in 0..=n{
            b.charge(1024,c)?;
            remainder[highest-n+k]-=&leading*&root[k];
        }
        if remainder.iter().any(|v|v.bits()>32768){
            return Err("E_LIMIT: exact finite contact common root proof coefficients".into());
        }
    }
}
fn enclosure_sign_on_cell(p:&Polynomial,low:&Fraction,high:&Fraction,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Restrict the original polynomial (delta time after its own clock
    // origin) to this independently identified rational root enclosure.
    let n=degree(p);
    let width=subtract(high,low);
    if low.1.sign()!=Sign::Plus||width.0.sign()!=Sign::Plus{return Err("E_CLOCK: open root witness domain".into());}
    let mut shifted:Polynomial=std::array::from_fn(|_|BigInt::from(0u8));
    for d in 0..=n{for k in d..=n{
        b.charge(2048,c)?;
        shifted[d]+=&p[k]*binomial(k,d)*low.0.pow((k-d) as u32)*low.1.pow((n-k+d) as u32);
    }}
    let controls=bernstein_controls(&shifted,&width.0,&width.1,b,c)?;
    Ok(controls[..=n].iter().all(|v|v.sign()!=Sign::Minus))
}
fn side(geometry:&Value,binding:&Value,anchor:&Value,domain:&Domain<'_>,b:&mut Budget,c:&AtomicBool)
    ->Result<([Point;3],Point,f64)>{
    let triangles=geometry["triangles"].as_array().ok_or("E_BINDING: original finite bracket source triangles")?;
    let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: original finite bracket source vertices")?;
    let mut found=None;
    for face in triangles{
        b.charge(32,c)?;
        if face["source"]==*binding&&found.replace(face).is_some(){
            return Err("E_BINDING: duplicate original finite bracket triangle identity".into());
        }
    }
    let source=found.ok_or("E_BINDING: original bound finite bracket triangle")?;
    let thickness=real(&source["thickness"])?;
    if thickness<0.{return Err("E_TYPE: actual nonnegative finite bracket thickness".into());}
    let indices=source["vertices"].as_array()
        .filter(|v|v.len()==3).ok_or("E_BINDING: actual finite triangle incidence")?;
    let weights=anchor["barycentric"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual finite bracket barycentrics")?;
    let weights=[real(&weights[0])?,real(&weights[1])?,real(&weights[2])?];
    if weights.iter().any(|v|*v<0.)||
        weights.iter().map(|&v|dyadic_scaled(v)).fold(BigInt::from(0u8),|a,v|a+v)!=dyadic_scaled(1.){
        return Err("E_BINDING: actual barycentric weights must place the original anchor exactly within its face".into());
    }
    let mut triangle=std::array::from_fn(|_|std::array::from_fn(|_|zero()));
    let mut location=std::array::from_fn(|_|zero());
    for i in 0..3{
        let vertex=vertices.get(size(&indices[i])?).ok_or("E_BINDING: actual finite bracket vertex address")?;
        let expressions=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact source vertex axes")?;
        for axis in 0..3{
            triangle[i][axis]=domain.evaluate(&expressions[axis],b,c)?;
            if weights[i]!=0.{
                let mut piece=triangle[i][axis].clone();piece.multiply(constant(weights[i]),domain.degree,b,c)?;
                location[axis].add(piece,false,b,c)?;
            }
        }
    }
    Ok((triangle,location,thickness))
}

pub(in super::super::super) fn observe(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        if program["collision"]["allowBoundSurfaceContact"]!=true||
            program["continuous"]["allowVariableContactNormalization"]!=true||
            real(&inputs["damping"])?!=0.||
            ["massMatrix","viscousMetric","potentialExpression","initialContactImpact","contactImpactBoundary","frontier"].into_iter()
                .any(|k|optional(inputs,k).is_some())||
            inputs["controlReceipts"].as_array().is_some_and(|v|!v.is_empty()){
            return Err("E_SCOPE: original normalized finite-root observation is not permission to execute a coupled flight".into());
        }
        cycle::validate_step_clock(inputs)?;
        let start=&inputs["clock"]["start"];let end=&inputs["clock"]["end"];
        let origin=cycle::rational(start)?;let terminal=cycle::rational(end)?;
        let plan=isolation_policy(&program["continuous"])?.ok_or("E_SCOPE: signed exact finite-root observation limits")?;
        let law=optional(inputs,"discoverContactImpact").ok_or("E_BINDING: original signed finite contact nomination")?;
        let constraint=&inputs["constraints"].as_array().filter(|v|v.len()==1)
            .ok_or("E_SCOPE: finite-root witness currently observes exactly one independently signed relation")?[0];
        let geometry=&inputs["collisionGeometry"];
        let coulomb=law["schema"]=="asterion.native-initial-coulomb-contact-impact/1";
        let coefficient=real(&constraint["friction"]["coefficient"])?;
        if constraint["id"]!=law["constraint"]||law.as_object().is_none_or(|v|v.len()!=5)||
            !(0. ..=1.).contains(&real(&law["restitution"])?)||
            real(&law["maximumMomentumResidualNewtonSeconds"])?<=0.||real(&law["maximumNormalSpeedResidualMetresPerSecond"])?<=0.||
            (!coulomb&&law["schema"]!="asterion.native-initial-frictionless-contact-impact/1")||
            (coulomb&&coefficient<=0.)||(!coulomb&&coefficient!=0.)||
            !super::super::super::friction::independently_admits_boundary(constraint,geometry,b,c)?{
            return Err("E_SCOPE: signed actual finite face pair and oriented source relation".into());
        }
        let preview=&inputs["state"];
        let n=preview["coordinates"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual original finite-contact coordinates")?.len();
        let q=super::super::super::vector(&preview["coordinates"],n,b)?;
        let velocity=super::super::super::vector(&preview["velocity"],n,b)?;
        let forces=super::super::super::vector(&inputs["forces"],n,b)?;
        if q.len()!=velocity.len()||
            ["coordinateUnits","forceUnits"].iter().zip(["m","N"]).any(|(key,unit)|
                inputs[*key].as_array().is_none_or(|rows|rows.len()!=n||rows.iter().any(|v|v!=unit))){
            return Err("E_SCOPE: actual finite-root observation needs Cartesian fixed inverse inertia".into());
        }
        b.reserve(bytes(n,64)?.checked_add(393216).ok_or("E_LIMIT: original bounded finite face worksets")?)?;
        let force=super::super::super::affine_time::ForceLaw::read(inputs,program,n,0.,b,c)?;
        if force.is_none()&&optional(inputs,"forceExpressions").is_some(){
            return Err("E_SCOPE: original nonlinear force law has no admitted exact bracket jet".into());
        }
        let time=real(&inputs["time"])?;
        let context=expression::State{coordinates:&q,velocity:&velocity,time:Some(time)};
        let metric=super::super::super::metric::Metric::parse(inputs,context,program,b,c)?;
        let (acceleration,jerk)=if let Some(source)=force{
            let nominal=super::super::super::metric::forces(inputs,context,program,b,c)?;
            (metric.inverse(&nominal,b,c)?,metric.inverse(&source.slope,b,c)?)
        }else{(metric.inverse(&forces,b,c)?,Vec::new())};
        let limits=[size(&program["maximumExpressionDepth"])?.min(64),size(&program["maximumExpressionNodes"])?.min(16384)];
        exact_source_accelerations(inputs,origin,&forces,&acceleration,&jerk,limits,b,c)?;
        let root=normalized_contact_polynomial(&constraint["expression"],preview,&acceleration,&jerk,[start,end],
            origin,limits,plan,b,c)?;
        match polynomial_clock(start,end,root.clone(),plan.0,plan.1,b,c){
            Ok(None)=>return Err("E_EVIDENCE: original finite bracket has no inward boundary".into()),
            Ok(Some(_))=>return Err("E_SCOPE: original inward event has an exact native key; use its exact finite boundary path".into()),
            Err(error) if !is_unrepresentable_contact_clock(error.as_ref())=>return Err(error),
            Err(_)=>{},
        }
        let (lower,upper,depth,cells)=root_bracket(origin,terminal,&root,plan,b,c)?;
        if !order(&lower,&upper).is_lt(){return Err("E_SCOPE: actual finite bracket requires an open independently isolated interval".into());}
        let o=fraction(origin);
        let low=subtract(&lower,&o);let high=subtract(&upper,&o);
        let domain=Domain{preview,acceleration:&acceleration,jerk:&jerk,origin,limits,degree:plan.2};
        let binding=&constraint["friction"]["geometryBinding"];
        if binding["first"]["component"]==binding["second"]["component"]{
            return Err("E_SCOPE: original finite bracket needs two distinct material contact components".into());
        }
        let (first,a,r1)=side(geometry,&binding["first"],&binding["anchors"]["first"],&domain,b,c)?;
        let (second,z,r2)=side(geometry,&binding["second"],&binding["anchors"]["second"],&domain,b,c)?;
        let offset=real(&constraint["friction"]["normalOffset"]["value"])?;
        if dyadic_scaled(-offset)!=dyadic_scaled(r1)+dyadic_scaled(r2){
            return Err("E_UNIDENTIFIED: exact original radii disagree with rounded material gap offset".into());
        }
        let first_area=cross(&difference(&first[1],&first[0],b,c)?,&difference(&first[2],&first[0],b,c)?,plan.2,b,c)?;
        let first_area=dot(&first_area,&first_area,plan.2,b,c)?;
        if strict_normalizer_sign(first_area.numerators,start,end,plan,b,c)?!=Sign::Plus{
            return Err("E_EVIDENCE: actual finite bracket needs a nondegenerate first face".into());
        }
        let e1=difference(&second[1],&second[0],b,c)?;
        let e2=difference(&second[2],&second[0],b,c)?;
        let normal=cross(&e1,&e2,plan.2,b,c)?;
        let area=dot(&normal,&normal,plan.2,b,c)?;
        if strict_normalizer_sign(area.numerators,start,end,plan,b,c)?!=Sign::Plus{
            return Err("E_EVIDENCE: actual finite bracket needs a nondegenerate oriented second face".into());
        }
        let displacement=difference(&a,&z,b,c)?;
        let transverse=cross(&normal,&displacement,plan.2,b,c)?;
        for component in transverse{
            if !vanishes_at_root(&component.numerators,&root,b,c)?{
                return Err("E_UNIDENTIFIED: oriented gap zero does not prove coincidence of the actual finite material anchors".into());
            }
        }
        // Every point of the original first triangle must remain on the
        // permitted side of its own anchor plane at this root. Convexity
        // then bounds the distance of all triangle pairs by the actual
        // source radii; no unseen nearest vertex or edge can be closer.
        let zero_clock=(BigInt::from(0u8),BigInt::from(1u8));
        let mut no_prior_penetration=true;
        for point in &first{
            let relative=difference(point,&a,b,c)?;
            let beyond=dot(&normal,&relative,plan.2,b,c)?;
            if !vanishes_at_root(&beyond.numerators,&root,b,c)?&&
                !enclosure_sign_on_cell(&beyond.numerators,&low,&high,b,c)?{
                return Err("E_UNIDENTIFIED: an actual first-face vertex may cross the independently proved finite support plane".into());
            }
            // The root isolator already proved the original anchor gap
            // nonnegative before this bracket. Only a separate swept
            // supporting-plane proof extends that to the complete pair.
            // Neither fact says that another pair or an earlier graze
            // was absent in the original scene.
            if order(&zero_clock,&low).is_lt(){
                no_prior_penetration&=enclosure_sign_on_cell(&beyond.numerators,&zero_clock,&low,b,c)?;
            }
        }
        Ok(json!({"schema":"asterion.native-original-finite-contact-bracket/1","state":"qualified-original-finite-contact-in-open-clock-bracket",
            "sourceWindow":inputs["clock"],"constraint":constraint["id"],"first":binding["first"],"second":binding["second"],
            "physicalRootLowerAbsolute":wire(&lower),"physicalRootUpperAbsolute":wire(&upper),"physicalRootPolynomialDegree":degree(&root),
            "completeIsolatingDepth":depth,"visitedIsolationCells":cells,"earlierInwardRootsExcludedInSignedRelation":true,
            "originalFaceAreaStrictlyPositive":true,"originalMaterialAnchorsAndFiniteSupportingPlaneProvedAtIsolatedRoot":true,
            "sameSignedFacePairPreBracketPenetrationExcluded":no_prior_penetration,"wholeSceneClearanceClaimed":false,
            "eventKey":null,"pointClockEqualityClaimed":false,"impulseProved":false,"trajectoryModified":false}))
    })
}

#[cfg(test)]
mod authored_fixture{
    use super::*;
    fn source(far:[f64;3],early_tip_shift:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let k=|v:f64|json!({"op":"constant","value":v});
        let coord=json!({"op":"coordinate","index":0});
        let tip=if early_tip_shift{e("add",vec![coord.clone(),e("sub",vec![json!({"op":"time"}),k(0.625)])])}
            else{coord.clone()};
        let first=[[k(0.),k(0.),coord.clone()],[k(1.),k(0.),coord],[k(0.),k(1.),tip]];
        // One original support triangle continuously stretches in Y;
        // the loaded triangle has a genuinely nonrepresentable contact time.
        let second=[[k(0.),k(0.),k(0.)],[k(1.),k(0.),k(0.)],
            [k(0.),e("add",vec![k(1.),json!({"op":"time"})]),k(0.)]];
        let edge=|i:usize,j:usize|e("sub",vec![second[i][j].clone(),second[0][j].clone()]);
        let area=(0..3).map(|p|{
            let i=(p+1)%3;let j=(p+2)%3;
            e("sub",vec![e("mul",vec![edge(1,i),edge(2,j)]),e("mul",vec![edge(1,j),edge(2,i)])])
        }).collect::<Vec<_>>();
        let length=e("sqrt",vec![e("add",area.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
        let normals=area.into_iter().map(|v|e("div",vec![v,length.clone()])).collect::<Vec<_>>();
        let near=[1.,0.,0.];
        let anchor=|face:&[[Value;3];3],w:[f64;3],i:usize|e("add",(0..3).map(|j|
            e("mul",vec![k(w[j]),face[j][i].clone()])).collect());
        let delta=(0..3).map(|i|e("sub",vec![anchor(&first,far,i),anchor(&second,near,i)])).collect::<Vec<_>>();
        let offset=k(-0.5);
        let gap=e("add",vec![e("add",(0..3).map(|i|e("mul",vec![normals[i].clone(),delta[i].clone()])).collect()),offset.clone()]);
        let a=json!({"component":"loaded","triangle":0});let z=json!({"component":"deforming","triangle":0});
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":first.iter().chain(&second).map(|p|json!({"position":p})).collect::<Vec<_>>(),
            "triangles":[{"source":a,"vertices":[0,1,2],"thickness":0.25},{"source":z,"vertices":[3,4,5],"thickness":0.25}]});
        let constraint=json!({"id":"actual-moving-finite","unit":"m","kind":"nonnegative","compliance":0.,
            "expression":gap,"friction":{"coefficient":0.,"normalOffset":offset,"normalVector":normals,"relativeDisplacement":delta,
                "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":a,"second":z,
                    "anchors":{"first":{"component":"loaded","triangle":0,"barycentric":far},
                        "second":{"component":"deforming","triangle":0,"barycentric":near}}}}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
            "operation":"observe-original-finite-contact-bracket","maximumExpressionNodes":2048,"maximumExpressionDepth":48,
            "continuous":{"allowPolynomialContactDiscovery":true,"allowVariableContactNormalization":true,"maximumIntervals":128,
                "maximumDepth":8,"maximumContactIsolationCells":512,"maximumContactIsolationDepth":32,"maximumContactPolynomialDegree":6},
            "collision":{"allowBoundSurfaceContact":true}});
        let input=json!({"time":0.,"dt":0.875,"damping":0.,"forces":[-2.],"inverseMass":{"diagonal":[1.]},
            "coordinateUnits":["m"],"forceUnits":["N"],"state":{"coordinates":[1.],"velocity":[0.]},
            "clock":{"start":{"numerator":0,"denominator":1},"end":{"numerator":7,"denominator":8},"units":"s"},
            "constraints":[constraint],"collisionGeometry":geometry,
            "discoverContactImpact":{"schema":"asterion.native-initial-frictionless-contact-impact/1","constraint":"actual-moving-finite",
                "restitution":0.5,"maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8}});
        (program,input)
    }
    #[test]
    fn original_stretching_face_has_a_qualified_open_contact_bracket_not_an_impulse(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (program,input)=source([1.,0.,0.],false);
        let witness=crate::owned_mechanics::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(witness["state"],"qualified-original-finite-contact-in-open-clock-bracket");
        assert!(witness["eventKey"].is_null());
        for key in ["pointClockEqualityClaimed","impulseProved","trajectoryModified","wholeSceneClearanceClaimed"]{assert_eq!(witness[key],false);}
        let endpoint=|field:&str|->f64{
            witness[field]["numerator"].as_str().unwrap().parse::<f64>().unwrap() /
                witness[field]["denominator"].as_str().unwrap().parse::<f64>().unwrap()
        };
        let lower=endpoint("physicalRootLowerAbsolute");
        let upper=endpoint("physicalRootUpperAbsolute");
        assert!(lower<libm::sqrt(0.5)&&upper>libm::sqrt(0.5)&&upper-lower<1e-8);
        assert_eq!(witness["sameSignedFacePairPreBracketPenetrationExcluded"],true);
        let (_,tip)=source([1.,0.,0.],true);
        let qualified=crate::owned_mechanics::execute(&program,&tip,&mut b,&c).unwrap();
        assert_eq!(qualified["sameSignedFacePairPreBracketPenetrationExcluded"],false);
        let (_,inconsistent)=source([0.,1.,0.],false);
        let error=crate::owned_mechanics::execute(&program,&inconsistent,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("does not prove coincidence of the actual finite material anchors"));
    }
}

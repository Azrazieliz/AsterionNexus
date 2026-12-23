//! Rebind a signed pair's material impact law at actual finite support.
//! Plane roots only nominate clocks. All three original point features are
//! checked again on the finite deforming face before any impulse is used.
use super::*;
use std::collections::BTreeMap;

pub(super) struct Policy{pub maximum_features:usize,pub maximum_edges:usize,pub maximum_roots:usize,reciprocal_vertices:bool}
impl Policy{
    pub(super) fn read(program:&Value)->Result<Option<Self>>{
        let Some(row)=optional(&program["continuous"],"automaticFiniteFaceFeatures")else{return Ok(None);};
        let features=size(&row["maximumPointFeatures"])?;
        let roots=size(&row["maximumPlaneRoots"])?;
        let edges=optional(row,"maximumEdgePairs").map(size).transpose()?.unwrap_or(0);
        let coulomb=optional(row,"allowCoulombMovingEdgeImpacts").map(|v|v.as_bool()
            .ok_or("E_BINDING: exact signed decision for moving edge impulse material")).transpose()?.unwrap_or(false);
        let reciprocal=optional(row,"allowReciprocalVertexFace").map(|v|v.as_bool()
            .ok_or("E_BINDING: exact signed decision for reciprocal finite vertex/face search")).transpose()?.unwrap_or(false);
        if row.as_object().is_none_or(|v|v.keys().any(|k|!matches!(k.as_str(),"maximumPointFeatures"|"maximumPlaneRoots"|
            "maximumEdgePairs"|"allowCoulombMovingEdgeImpacts"|"allowReciprocalVertexFace")))||
            coulomb&&(edges==0||program["warmStart"]==true)||
            features==0||features>12_288||roots==0||roots>73_728||
            row.get("maximumEdgePairs").is_some()&&!(1..=36_864).contains(&edges)||
            program["continuous"]["allowVariableContactNormalization"]!=true||
            program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true{
            return Err("E_SCOPE: signed independent finite-feature discovery needs bounded original plane isolation, not a simultaneous sustained clock policy".into());
        }
        Ok(Some(Self{maximum_features:features,maximum_edges:edges,maximum_roots:roots,reciprocal_vertices:reciprocal}))
    }
}

pub(in crate::owned_mechanics) type Corners<'a>=[[&'a [Value];3];2];
pub(in crate::owned_mechanics) fn corners<'a>(geometry:&'a Value,binding:&Value,b:&mut Budget,c:&AtomicBool)->Result<Corners<'a>>{
    let triangles=geometry["triangles"].as_array().ok_or("E_BINDING: original finite witness triangles")?;
    let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: original finite witness vertices")?;
    let mut result=[[&[][..];3];2];
    for (side,key) in ["first","second"].into_iter().enumerate(){
        let mut selected=None;
        for row in triangles{
            b.charge(32,c)?;
            if row["source"]==binding[key]&&selected.replace(row).is_some(){
                return Err("E_BINDING: exact finite feature triangle must be uniquely identified".into());
            }
        }
        let row=selected.ok_or("E_BINDING: actual nominated face is not in the original collision mesh")?;
        if real(&row["thickness"])?!=0.{return Err("E_SCOPE: automatic point-to-face rebinding requires a zero-offset sheet law".into());}
        let ids=row["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact finite triangle extent")?;
        for (local,id) in ids.iter().enumerate(){
            result[side][local]=vertices.get(size(id)?).ok_or("E_BINDING: original auto-contact corner identity")?["position"]
                .as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual original world coordinates")?;
        }
    }
    Ok(result)
}
fn arithmetic(op:&str,args:Vec<Value>,b:&mut Budget)->Result<Value>{
    b.reserve(bytes(args.capacity(),std::mem::size_of::<Value>())?.checked_add(512).ok_or("E_LIMIT: auto-contact expression node")?)?;
    Ok(json!({"op":op,"args":args}))
}
fn constant(v:f64,b:&mut Budget)->Result<Value>{b.reserve(512)?;Ok(json!({"op":"constant","value":v}))}
fn point(face:[&[Value];3],weights:[f64;3],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut terms=Vec::new();terms.try_reserve_exact(3)?;
    for (i,w) in weights.into_iter().enumerate(){
        let coefficient=constant(w,b)?;
        let term=copy(&face[i][axis],b,c)?;
        terms.push(arithmetic("mul",vec![coefficient,term],b)?);
    }
    arithmetic("add",terms,b)
}
fn displacement(corners:Corners<'_>,corner:usize,w:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut a=[0.;3];a[corner]=1.;
    displacement_between(corners,[a,w],b,c)
}
fn displacement_between(corners:Corners<'_>,[a,w]:[[f64;3];2],b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut result=Vec::new();result.try_reserve_exact(3)?;
    for axis in 0..3{
        let first=point(corners[0],a,axis,b,c)?;
        let second=point(corners[1],w,axis,b,c)?;
        result.push(arithmetic("sub",vec![first,second],b)?);
    }
    Ok(result)
}
fn projected(axes:&Value,delta:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let axes=axes.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual original signed material frame extent")?;
    let mut product=Vec::new();product.try_reserve_exact(3)?;
    for (a,z) in axes.iter().zip(delta){
        let first=copy(a,b,c)?;let second=copy(z,b,c)?;
        product.push(arithmetic("mul",vec![first,second],b)?);
    }
    arithmetic("add",product,b)
}
fn gap(law:&Value,delta:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let projected=projected(&law["normalVector"],delta,b,c)?;
    let offset=copy(&law["normalOffset"],b,c)?;
    arithmetic("add",vec![projected,offset],b)
}
pub(in crate::owned_mechanics) fn rebound(source:&Value,geometry:&Value,corners:Corners<'_>,corner:usize,w:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let delta=displacement(corners,corner,w,b,c)?;
    let mut actual=copy(source,b,c)?;
    let law=&mut actual["friction"];
    let terms=law["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual authorized material tangent frame")?;
    let tangent=[projected(&terms[0],&delta,b,c)?,projected(&terms[1],&delta,b,c)?];
    let equation=gap(law,&delta,b,c)?;
    let mut first=[0.;3];first[corner]=1.;
    law["relativeDisplacement"]=Value::Array(delta);
    law["expressions"]=Value::Array(Vec::from(tangent));
    law["geometryBinding"]["anchors"]["first"]["barycentric"]=json!(first);
    law["geometryBinding"]["anchors"]["second"]["barycentric"]=json!(w);
    actual["expression"]=equation;
    if !super::super::friction::independently_admits_boundary(&actual,geometry,b,c)?{
        return Err("E_BINDING: independently rebound finite feature did not preserve original authority".into());
    }
    Ok(actual)
}

/// Reverse only the search convention for an independently enrolled
/// isotropic pair. Surface authority, material, thickness, restitution
/// and exact constraint identity remain on the same immutable originals.
fn reciprocal_template(source:&Value,geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let original=&source["friction"]["geometryBinding"];
    let [a,z]=corners(geometry,original,b,c)?;
    let material=[z,a];
    let edge=|i:usize,k:usize,b:&mut Budget|->Result<Value>{
        let z=copy(&a[i][k],b,c)?;let a=copy(&a[0][k],b,c)?;
        arithmetic("sub",vec![z,a],b)
    };
    let mut cross=Vec::new();cross.try_reserve_exact(3)?;
    for k in 0..3{
        let (i,j)=((k+1)%3,(k+2)%3);
        let x=edge(1,i,b)?;let y=edge(2,j,b)?;
        let term=arithmetic("mul",vec![x,y],b)?;
        let x=edge(1,j,b)?;let y=edge(2,i,b)?;
        let other=arithmetic("mul",vec![x,y],b)?;
        cross.push(arithmetic("sub",vec![term,other],b)?);
    }
    let normal=Value::Array(super::super::edge_impact_binding::unit_axes(cross,b,c)?);
    let tangent=super::super::edge_impact_binding::tangent_frame(a,0,&normal,b,c)?;
    let displacement=displacement(material,0,[1.,0.,0.],b,c)?;
    let tangent_equations=[projected(&tangent[0],&displacement,b,c)?,projected(&tangent[1],&displacement,b,c)?];
    let mut changed=copy(source,b,c)?;
    let law=&mut changed["friction"];
    law["normalVector"]=normal;law["relativeDisplacement"]=Value::Array(displacement);
    law["basisVectors"]=tangent;law["expressions"]=json!(tangent_equations);
    for (new,old) in [("first","second"),("second","first")]{
        law["geometryBinding"][new]=copy(&original[old],b,c)?;
        law["geometryBinding"]["anchors"][new]=copy(&original["anchors"][old],b,c)?;
        law["geometryBinding"]["anchors"][new]["barycentric"]=json!([1.,0.,0.]);
    }
    let displacement=law["relativeDisplacement"].as_array().ok_or("E_INVARIANT: actual reciprocal finite displacement")?;
    let expression=gap(law,displacement,b,c)?;
    changed["expression"]=expression;
    if !super::super::friction::independently_admits_boundary(&changed,geometry,b,c)?{
        return Err("E_BINDING: actual signed opposite face could not reopen its original material geometry".into());
    }
    Ok(changed)
}

fn time_offset(start:&Value,at:&Value)->Result<(BigInt,BigInt)>{
    let a=cycle::rational(start)?;let z=cycle::rational(at)?;
    Ok((BigInt::from(z.numerator)*BigInt::from(a.denominator)-BigInt::from(a.numerator)*BigInt::from(z.denominator),
        BigInt::from(a.denominator)*BigInt::from(z.denominator)))
}
fn derivative_sign(p:&Polynomial,numerator:&BigInt,denominator:&BigInt,b:&mut Budget,c:&AtomicBool)->Result<Sign>{
    let order=degree(p);
    let mut value=BigInt::from(0u8);
    for (i,coefficient) in p.iter().enumerate().take(order+1).skip(1){
        b.charge(768,c)?;
        value+=coefficient*BigInt::from(i)*numerator.pow((i-1)as u32)*denominator.pow((order-i)as u32);
    }
    Ok(value.sign())
}
fn native_exact_pose(preview:&Value,acceleration:&[f64],jerk:&[f64],start:&Value,at:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<f64>,f64)>{
    let extent=acceleration.len();
    let position=super::super::vector(&preview["coordinates"],extent,b)?;
    let velocity=super::super::vector(&preview["velocity"],extent,b)?;
    let (t,den)=time_offset(start,at)?;
    let key=super::super::interval::rational_clock_key(cycle::rational(at)?);
    let from=super::super::interval::rational_clock_key(cycle::rational(start)?);
    let (begin,dt)=cycle::clock_projection(start,at)?;
    let shift=BigInt::from(1u8)<<1074usize;
    if !key.defined||key.low!=key.high||!from.defined||from.low!=from.high||from.low!=begin||
        begin+dt!=key.low||dyadic_scaled(dt)*&den!=&t*&shift{
        return Err("E_UNIDENTIFIED: finite automatic feature needs an actual exact runtime pose clock".into());
    }
    let denominator=den.pow(3)*6u8;
    let v_factor=&t*den.pow(2)*6u8;
    let a_factor=t.pow(2)*&den*3u8;
    let j_factor=t.pow(3);
    b.reserve(bytes(extent,8)?)?;
    let mut pose=Vec::new();pose.try_reserve_exact(extent)?;
    let ballistic=acceleration.iter().any(|a|*a!=0.);
    for (i,((x,v),a)) in position.into_iter().zip(velocity).zip(acceleration.iter().copied()).enumerate(){
        b.charge(1024,c)?;
        let j=jerk.get(i).copied().unwrap_or(0.);
        let q=if !jerk.is_empty(){x+dt*(v+dt*(0.5*a+dt/6.*j))}
            else if ballistic{x+dt*v+(0.5*dt*dt)*a}else{x+dt*v};
        let exact=dyadic_scaled(x)*&denominator+dyadic_scaled(v)*&v_factor+dyadic_scaled(a)*&a_factor+dyadic_scaled(j)*&j_factor;
        if !q.is_finite()||dyadic_scaled(q)*&denominator!=exact{
            return Err("E_UNIDENTIFIED: native candidate pose is not the exact original finite-body drift".into());
        }
        pose.push(q);
    }
    Ok((pose,key.low))
}

fn source_triangle(source:[&[Value];3],state:super::super::expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<[[f64;3];3]>{
    let mut result=[[0.;3];3];
    for (original,target) in source.into_iter().zip(&mut result){
        for (expr,q) in original.iter().zip(target){
            *q=super::super::initial_impact::rest_position(expr,state,true,program,b,c)?;
        }
    }
    Ok(result)
}

pub(super) struct Feature<'a>{pub clock:Value,pub request:&'a Value,pub constraint:Value,pub witness:Value}

#[derive(Clone,Copy)]
enum FiniteCursor{Vertex(usize),Edge(usize,usize)}

/// A feature may have a later nonrepresentable plane root. It must not
/// mask another feature's earlier exact finite event, but every deferred
/// source has to prove absence of an earlier or tied unresolved root on
/// the complete (closed at the end) chosen prefix.
fn resolve_features<'a>(cursors:impl Iterator<Item=FiniteCursor>,mut scan:impl FnMut(FiniteCursor,Option<&Value>,&mut Budget)->Result<Option<Feature<'a>>>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Feature<'a>>>{
    let (selected,held)=b.with_live_scope(|b|->Result<_>{
        b.reserve(8192)?;
        let mut selected:Option<Feature<'a>>=None;
        let mut selected_held=0;
        let mut selected_tied=false;
        let mut deferred=Vec::new();
        let mut failure=None;
        let mut retain=|candidate:Feature<'a>,selected:&mut Option<Feature<'a>>,tied:&mut bool,b:&mut Budget|->Result<bool>{
            if let Some(current)=selected.as_ref(){
                match cycle::rational(&candidate.clock)?.compare(&cycle::rational(&current.clock)?)?{
                    std::cmp::Ordering::Equal=>{*tied=true;return Ok(false);},
                    std::cmp::Ordering::Greater=>return Ok(false),
                    std::cmp::Ordering::Less=>{},
                }
            }
            let held=super::super::held(&candidate.constraint,b,c)?.checked_add(super::super::held(&candidate.witness,b,c)?)
                .and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: retained original finite feature witness")?;
            b.reserve(held)?;
            *selected=Some(candidate);
            b.release(selected_held);
            selected_held=held;
            *tied=false;
            Ok(true)
        };
        for cursor in cursors{
            b.charge(32,c)?;
            match scan(cursor,selected.as_ref().map(|one|&one.clock),b){
                Ok(Some(candidate))=>{retain(candidate,&mut selected,&mut selected_tied,b)?;},
                Ok(None)=>{},
                Err(error) if is_unrepresentable_contact_clock(error.as_ref())=>{
                    deferred.push(cursor);failure=Some(error);
                }
                Err(error)=>return Err(error),
            }
        }
        while !deferred.is_empty(){
            if selected.is_none(){return Err(failure.ok_or("E_INVARIANT: unresolved original finite candidate without diagnostic")?);}
            let mut next=Vec::new();
            let mut advanced=false;
            for cursor in deferred{
                b.charge(32,c)?;
                match scan(cursor,selected.as_ref().map(|one|&one.clock),b){
                    Ok(Some(candidate))=>{advanced|=retain(candidate,&mut selected,&mut selected_tied,b)?;},
                    Ok(None)=>{},
                    Err(error) if is_unrepresentable_contact_clock(error.as_ref())=>{
                        next.push(cursor);failure=Some(error);
                    }
                    Err(error)=>return Err(error),
                }
            }
            if !next.is_empty()&&!advanced{return Err(failure.ok_or("E_INVARIANT: unresolved exact contact prefix without diagnostic")?);}
            deferred=next;
        }
        if selected_tied{return Err("E_UNIDENTIFIED: same signed pair has simultaneous distinct finite impact features".into());}
        Ok((selected,selected_held))
    })?;
    if held!=0{b.reserve(held)?;}
    Ok(selected)
}

#[allow(clippy::too_many_arguments)]
fn nearest_feature<'a>(request:&'a Value,source:&Value,geometry:&Value,program:&Value,preview:&Value,
    acceleration:&[f64],jerk:&[f64],clock:[&Value;2],limits:[usize;2],plan:(usize,usize,usize),
    roots:&mut usize,also_edges:bool,reciprocal_competition:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Feature<'a>>>{
    let law=&source["friction"];let binding=&law["geometryBinding"];
    if binding["normal"]!="oriented-second-face"||binding["first"]["component"]==binding["second"]["component"]||
        real(&law["normalOffset"]["value"])?!=0.{
        return Err("E_SCOPE: automatic finite features require the original signed distinct zero-offset face pair".into());
    }
    let material=corners(geometry,binding,b,c)?;
    let rotating=super::super::cartesian_face_slide::impact_chart(law)?;
    let original_world=std::array::from_fn(|i|std::array::from_fn(|axis|&material[i/3][i%3][axis]));
    let proper=if let Some(chart)=rotating{
        if also_edges{return Err("E_SCOPE: signed proper-carrier vertex-face impact uses its finite point proof; automatic edge impact is separately enrolled".into());}
        Some(super::super::collision::admit_native_impact_carrier(original_world,chart,program,b,c)?)
    }else{None};

    let vertices=(0..3).filter(|&corner| !rotating.and_then(|chart|chart.impact_pivot_corner).is_some_and(|pivot|pivot!=corner))
        .map(FiniteCursor::Vertex);
    let edge_count=if also_edges{9}else{0};
    let edges=(0..edge_count).map(|i|FiniteCursor::Edge(i/3,i%3));
    resolve_features(vertices.chain(edges),|cursor,selected_clock,b|{
        let prefix=selected_clock.unwrap_or(clock[1]);
        let corner=match cursor{
            FiniteCursor::Vertex(corner)=>corner,
            FiniteCursor::Edge(i,j)=>return edge_feature(request,source,geometry,material,program,preview,acceleration,jerk,
                [clock[0],prefix],limits,plan,roots,[i,j],b,c),
        };
        // The orientation equation does not depend on the choice of point
        // ON the second plane. Use a provably affine one-hot point while
        // searching, then rebind exact finite barycentrics only after hit.
        b.with_live_scope(|b|->Result<Option<Feature<'a>>>{
            b.reserve(98304)?;
            let origin=cycle::rational(clock[0])?;
            let original=if let (Some(chart),Some(carrier))=(rotating,proper){
                let axial=|index:usize,b:&mut Budget|->Result<Value>{
                    if let Some([local,origin])=carrier.invariant_world_axis_terms(index){
                        // Both actual proper axial rotations preserve precisely
                        // this source component; no other world coordinates
                        // are treated as local or suppressed in verification.
                        let a=copy(local,b,c)?;let z=copy(origin,b,c)?;
                        arithmetic("add",vec![a,z],b)
                    }else{copy(carrier.locals[index][chart.axis],b,c)}
                };
                let focal=axial(corner,b)?;
                let sheet=axial(3,b)?;
                let equation=arithmetic("sub",if chart.sign>0.{vec![focal,sheet]}else{vec![sheet,focal]},b)?;
                // The metric-coordinate projected gap is polynomial in
                // the actual force-driven trajectory even when transverse
                // world geometry carries transcendental rotation.
                let mut nodes=0;
                along_jets(&equation,preview,acceleration,jerk,[2,6],Some(origin),limits,plan.2,0,&mut nodes,b,c)?
            }else{
                let shift=displacement(material,corner,[1.,0.,0.],b,c)?;
                let equation=gap(law,&shift,b,c)?;
                normalized_contact_polynomial(&equation,preview,acceleration,jerk,[clock[0],prefix],origin,limits,plan,b,c)?
            };
            if degree(&original)>plan.2{return Err("E_SCOPE: actual proper-carrier source exceeds the granted exact local impact degree".into());}
            let mut search=original.clone();
            let start_order=search.iter().position(|v|v.sign()!=Sign::NoSign);
            let Some(start_order)=start_order else{return Ok(None);};
            if start_order>0{
                // The caller handles an explicitly signed leading
                // impact. Crossing at the start without one cannot be
                // mislabeled a later supported event.
                if search[start_order].sign()==Sign::Minus{
                    return Err("E_EVIDENCE: incoming original feature already at its oriented plane boundary".into());
                }
                search.rotate_left(start_order);
            }
            // Deflate every independently resolved sign change, including
            // outward roots and passes outside the finite support. Positive
            // deflation preserves the remaining actual root set; derivative
            // direction is always checked on the undeflated original law.
            while degree(&search)>0{
                b.charge(512,c)?;
                if search[0].sign()==Sign::Minus{for coefficient in &mut search{*coefficient=-std::mem::take(coefficient);}}
                let Some(at)=b.with_live_scope(|b|polynomial_clock(clock[0],prefix,search.clone(),plan.0,plan.1,b,c))?
                    else{return Ok(None);};
                *roots=roots.checked_sub(1).ok_or("E_LIMIT: signed automatic finite feature plane-root grant exhausted")?;
                let (t,den)=time_offset(clock[0],&at)?;
                if derivative_sign(&original,&t,&den,b,c)?==Sign::Minus{
                    let (q,time)=native_exact_pose(preview,acceleration,jerk,clock[0],&at,b,c)?;
                    let zeros=vec![0.;q.len()];b.reserve(bytes(q.len(),8)?)?;
                    let state=super::super::expression::State{coordinates:&q,velocity:&zeros,time:Some(time)};
                    if let Some(chart)=rotating.filter(|chart|chart.impact_pivot_corner.is_some()){
                        let (p,z)=super::super::rotating_face::exact_independent_pivot_contact(original_world,chart,state,program,b,c)?;
                        let bounds=crate::native_geometry::exact_triangle_weights(p,z,b,c)?
                            .ok_or("E_UNIDENTIFIED: independently rotating body pivot first inward plane pass is outside its actual finite support")?;
                        if bounds.iter().any(|v|v[0]<=0.||v[0]!=v[1]||v[1]>=1.){
                            return Err("E_UNIDENTIFIED: independent pivot impact needs exact strictly interior original material support weights".into());
                        }
                        let weights=bounds.map(|v|v[0]);
                        if !crate::native_geometry::exact_barycentric_point(p,z,weights,b,c)?{
                            return Err("E_BINDING: exact independent pivot witness did not reopen actual original support".into());
                        }
                        let actual=rebound(source,geometry,material,corner,weights,b,c)?;
                        let witness=json!({"constraint":request["constraint"],"clock":at,"first":binding["first"],"second":binding["second"],
                            "actualFirstVertexCorner":corner,"actualSecondFaceWeights":weights,"strictFiniteFaceInterior":true,
                            "frame":chart.impact_metric_reference(),"actualProperCarrierPreservesWorldMetric":false,
                            "independentlyRotatingOriginalOperativePoses":true,"bodyAndSupportRotationAxesAreNonparallel":true,
                            "exactOriginalPivotAndFiniteSupportReopened":true,"otherOriginalBodyCornersPositiveAtImpact":true,
                            "earlierUnsupportedPlanePassesExcluded":true});
                        return Ok(Some(Feature{clock:at,request,constraint:actual,witness}));
                    }
                    let [a,z]=if let Some(chart)=rotating{
                        super::super::rotating_face::exact_local_impact_pose(original_world,chart,state,program,b,c)?
                    }else{[source_triangle(material[0],state,program,b,c)?,source_triangle(material[1],state,program,b,c)?]};
                    if let Some(bounds)=crate::native_geometry::exact_triangle_weights(a[corner],z,b,c)?
                        .filter(|weights|!also_edges&&!reciprocal_competition||weights.iter().all(|w|w[1]>0.)){
                        if bounds.iter().any(|v|v[0]<=0.||v[0]!=v[1]){
                            return Err("E_UNIDENTIFIED: finite feature changes to an edge/vertex or requires nonrepresentable original face weights".into());
                        }
                        let weights=bounds.map(|v|v[0]);
                        if !crate::native_geometry::exact_barycentric_point(a[corner],z,weights,b,c)?{
                            return Err("E_BINDING: exact original finite witness did not reopen attributed support".into());
                        }
                        let actual=rebound(source,geometry,material,corner,weights,b,c)?;
                        let witness=json!({"constraint":request["constraint"],"clock":at,"first":binding["first"],"second":binding["second"],
                            "actualFirstVertexCorner":corner,"actualSecondFaceWeights":weights,"strictFiniteFaceInterior":true,
                            "frame":if rotating.is_some_and(|chart|!chart.independent_axial_impact()){
                                "independently-proved-original-proper-carrier-reference"
                            }else{"original-world"},
                            "actualProperCarrierPreservesWorldMetric":rotating.is_some_and(|chart|!chart.independent_axial_impact()),
                            "independentlyRotatingOriginalOperativePoses":rotating.is_some_and(|chart|chart.independent_axial_impact()),
                            "sourceVerticesReopenedExactly":true,"earlierUnsupportedPlanePassesExcluded":true});
                        return Ok(Some(Feature{clock:at,request,constraint:actual,witness}));
                    }
                    // Lack of an interior point is not absence of all
                    // physical contact. Only independently separated
                    // entire finite sheets permit discarding this pass.
                    let envelope=crate::native_geometry::exact_triangle_envelopes(a,z,[0.;2],None,None,b,c)?;
                    if !also_edges&&!reciprocal_competition&&envelope.thickness!=std::cmp::Ordering::Greater&&
                        selected_clock.is_none_or(|proved|proved!=&at){
                        return Err("E_UNIDENTIFIED: actual sheets meet at an unsupported or ambiguous feature of the nominated plane pass".into());
                    }
                }
                let factor=RationalGap::sparse([(0,-t),(1,den)],BigInt::from(1u8)).numerators;
                search=positive_divisor_quotient(&search,&factor,b,c)?
                    .ok_or("E_INVARIANT: independently certified automatic plane root does not reconstruct its exact factor")?;
            }
            Ok(None)
        })
    },b,c)
}

#[allow(clippy::too_many_arguments)]
pub(super) fn nominate<'a>(authored:&[(&'a Value,&Value)],catalog:&BTreeMap<&str,&Value>,interval:&Value,
    program:&Value,preview:&Value,acceleration:&[f64],jerk:&[f64],limits:[usize;2],plan:(usize,usize,usize),
    policy:&Policy,configuration_drift:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<Feature<'a>>>{
    let actual_eligible=|source:&Value|->Result<bool>{
        Ok(policy.reciprocal_vertices&&super::super::cartesian_face_slide::impact_chart(&source["friction"])?.is_none())
    };
    let mut feature_extent=0usize;
    for &(request,_) in authored{
        b.charge(16,c)?;
        let id=request["constraint"].as_str().ok_or("E_BINDING: exact independently signed finite pair id")?;
        let source=*catalog.get(id).ok_or("E_BINDING: exact original signed finite pair")?;
        feature_extent=feature_extent.checked_add(if actual_eligible(source)?{6}else{3})
            .ok_or("E_LIMIT: actual finite vertex roster")?;
    }
    if feature_extent>policy.maximum_features{
        return Err("E_LIMIT: complete original finite feature roster exceeds its signed work bound".into());
    }
    let coulomb_edges=super::super::edge_impact_binding::coulomb_authorized(program);
    let include_edges=|source:&Value|policy.maximum_edges>0&&
        (source["friction"]["coefficient"].as_f64()==Some(0.)||coulomb_edges&&
            source["friction"]["coefficient"].as_f64().is_some_and(|mu|mu>0.));
    if policy.maximum_edges>0{
        let mut applicable=0usize;
        for &(request,_) in authored{
            b.charge(16,c)?;
            let id=request["constraint"].as_str().ok_or("E_BINDING: original finite material law id")?;
            let source=*catalog.get(id).ok_or("E_BINDING: original finite material law")?;
            if include_edges(source){
                applicable=applicable.checked_add(9).ok_or("E_LIMIT: original signed edge-pair roster")?;
            }
        }
        if applicable>policy.maximum_edges{
            return Err("E_LIMIT: complete original finite edge-pair roster exceeds its signed work bound".into());
        }
    }
    let current=cycle::rational(&interval["clock"]["start"])?;
    let forces=interval["forces"].as_array().ok_or("E_BINDING: actual finite contact force vector")?;
    let mut nonzero=false;
    for force in forces{b.charge(4,c)?;nonzero|=real(force)?!=0.;}
    // A configuration drift uses the same fixed preview velocity for
    // nomination, but its original total force and variable inertia are
    // independently proved on every retained flight by the caller.
    if configuration_drift{
        if !jerk.is_empty()||acceleration.iter().any(|&value|value!=0.){
            return Err("E_INVARIANT: configuration contact nomination is an affine drift only".into());
        }
    }else if !jerk.is_empty()||nonzero{
        let forces=super::super::vector(&interval["forces"],acceleration.len(),b)?;
        bounded_event::exact_source_accelerations(interval,current,&forces,acceleration,jerk,limits,b,c)?;
    }
    let mut remaining=policy.maximum_roots;
    let mut candidates=Vec::new();candidates.try_reserve_exact(authored.len())?;b.reserve(bytes(authored.len(),128)?)?;
    let mut deferred=Vec::new();deferred.try_reserve_exact(authored.len())?;b.reserve(bytes(authored.len(),256)?)?;
    let original_end=&interval["clock"]["end"];
    let earlier=|rows:&[Feature<'a>]|->Result<Option<Value>>{
        let mut selected:Option<&Value>=None;
        for row in rows{
            if let Some(old)=selected{
                if !cycle::rational(&row.clock)?.compare(&cycle::rational(old)?)?.is_lt(){continue;}
            }
            selected=Some(&row.clock);
        }
        Ok(selected.cloned())
    };
    let mut observe=|request:&'a Value,end:&Value,b:&mut Budget|->Result<Option<Feature<'a>>>{
        let id=request["constraint"].as_str().ok_or("E_BINDING: original finite material law id")?;
        let source=*catalog.get(id).ok_or("E_BINDING: original finite material law")?;
        let geometry=&interval["collisionGeometry"];
        let start=&interval["clock"]["start"];
        let reciprocal=actual_eligible(source)?;
        let (mut forward,deferred_forward)=match nearest_feature(request,source,geometry,program,preview,acceleration,jerk,
            [start,end],limits,plan,&mut remaining,include_edges(source),reciprocal,b,c){
            Ok(found)=>(found,None),
            Err(error) if reciprocal&&is_unrepresentable_contact_clock(error.as_ref())=>(None,Some(error)),
            Err(error)=>return Err(error),
        };
        if !reciprocal{return Ok(forward);}
        let prefix=forward.as_ref().map_or(end,|v|&v.clock);
        let reverse=b.with_live_scope(|b|->Result<Option<Feature<'a>>>{
            let template=reciprocal_template(source,geometry,b,c)?;
            let Some(mut found)=nearest_feature(request,&template,geometry,program,preview,acceleration,jerk,
                [start,prefix],limits,plan,&mut remaining,false,true,b,c)?else{return Ok(None);};
            found.witness["reciprocalOriginalVertexFace"]=json!(true);
            Ok(Some(found))
        })?;
        let Some(reverse)=reverse else{
            if let Some(error)=deferred_forward{return Err(error);}
            return Ok(forward);
        };
        if deferred_forward.is_some(){
            // The late, unrepresentable possibility in the other original
            // orientation is not a reason to discard an earlier exact hit.
            // Reprove the entire prefix, including the exact selected key;
            // ties or an earlier unresolved physical root still fail.
            forward=nearest_feature(request,source,geometry,program,preview,acceleration,jerk,
                [start,&reverse.clock],limits,plan,&mut remaining,include_edges(source),true,b,c)?;
        }
        if let Some(prior)=&forward{
            match cycle::rational(&reverse.clock)?.compare(&cycle::rational(&prior.clock)?)?{
                std::cmp::Ordering::Greater=>return Ok(forward),
                std::cmp::Ordering::Equal=>return Err("E_UNIDENTIFIED: simultaneous distinct reciprocal finite contact features require separate signed allocation".into()),
                std::cmp::Ordering::Less=>{},
            }
        }
        let retained=super::super::held(&reverse.constraint,b,c)?.checked_add(super::super::held(&reverse.witness,b,c)?)
            .and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: retained original reciprocal vertex witness")?;
        b.reserve(retained)?;
        Ok(Some(reverse))
    };
    for &(request,_) in authored{
        b.charge(64,c)?;
        let limit=earlier(&candidates)?;
        match observe(request,limit.as_ref().unwrap_or(original_end),b){
            Ok(Some(candidate))=>candidates.push(candidate),
            Ok(None)=>{},
            Err(error) if limit.is_none()&&is_unrepresentable_contact_clock(error.as_ref())=>{
                b.reserve(2048)?;deferred.push((request,error));
            }
            Err(error)=>return Err(error),
        }
    }
    for (request,error) in deferred{
        // A later unresolved root may not mask a fully checked earlier
        // physical event, but prove the entire preceding window including
        // its endpoint. A tied or earlier unresolved event blocks publication.
        let prefix=earlier(&candidates)?.ok_or(error)?;
        if let Some(candidate)=observe(request,&prefix,b)?{candidates.push(candidate);}
    }

    Ok(candidates)
}

pub(super) fn install(interval:&mut Value,incoming:&[Value],outgoing:&[Feature<'_>],
    boundary:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut active=BTreeMap::<&str,&Value>::new();
    for row in incoming{
        let id=row["id"].as_str().ok_or("E_BINDING: retained actual incoming finite material identity")?;
        if active.insert(id,row).is_some(){return Err("E_BINDING: duplicate retained actual finite contact".into());}
    }
    let mut next=Vec::new();
    for feature in outgoing.iter().filter(|v|boundary.is_some_and(|end|end==&v.clock)){
        let id=feature.constraint["id"].as_str().ok_or("E_BINDING: actual outgoing finite material identity")?;
        if let Some(prior)=active.insert(id,&feature.constraint){
            if prior!=&feature.constraint{
                return Err("E_UNIDENTIFIED: one flight requires different retained material witnesses for the same signed pair".into());
            }
        }
        next.push(copy(&feature.constraint,b,c)?);
    }
    let mut rows=Vec::new();rows.try_reserve_exact(active.len())?;
    for row in active.into_values(){rows.push(copy(row,b,c)?);}
    interval["constraints"]=Value::Array(rows);
    Ok(next)
}

#[cfg(test)]
mod future_owned_workflow {
    use super::*;

    fn proper_carrier_impact_fixture(mismatched:bool, independent_axial:bool, independent_pivot:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|x:f64|json!({"op":"constant","value":x});
        let time=json!({"op":"time"});
        let q=json!({"op":"coordinate","index":0});
        let spin=|rate:f64|{
            let local_clock=if independent_axial{e("sub",vec![time.clone(),c(1.)])}else{time.clone()};
            let angle=e("mul",vec![c(rate),local_clock]);
            let sin=e("sin",vec![angle.clone()]);let cos=e("cos",vec![angle]);
            if independent_axial{
                [[cos.clone(),e("neg",vec![sin.clone()]),c(0.)],[sin,cos,c(0.)],[c(0.),c(0.),c(1.)]]
            }else{
                [[cos.clone(),c(0.),sin.clone()],[c(0.),c(1.),c(0.)],[e("neg",vec![sin]),c(0.),cos]]
            }
        };
        let r=spin(0.125);
        let body_r=if independent_pivot{
            let angle=e("mul",vec![c(-0.25),time.clone()]);
            let sin=e("sin",vec![angle.clone()]);let cos=e("cos",vec![angle]);
            [[c(1.),c(0.),c(0.)],[c(0.),cos.clone(),e("neg",vec![sin.clone()])],[c(0.),sin,cos]]
        }else if independent_axial{spin(-0.25)}else{r.clone()};
        let drift=|speed|e("mul",vec![c(speed),time.clone()]);
        let support_shift=if independent_axial{[drift(0.125),c(0.),c(0.)]}
            else{[drift(0.25),c(0.),drift(-0.125)]};
        let body_shift=if independent_axial{[drift(0.375),c(0.),c(0.)]}else{support_shift.clone()};
        let world=|local:[Value;3],pose:&[[Value;3];3],shift:&[Value;3],other:bool|{
            std::array::from_fn::<_,3,_>(|i|{
                let mut row=(0..3).map(|j|e("mul",vec![pose[i][j].clone(),local[j].clone()])).collect::<Vec<_>>();
                row.push(if other&&i==0{e("add",vec![shift[i].clone(),c(0.125)])}else{shift[i].clone()});
                e("add",row)
            })
        };
        let x=if independent_axial{0.28125}else{0.53125};
        let a=if independent_pivot{
            let original_corner=[c(0.125),c(0.),c(0.)];
            let local_moving=[e("add",vec![c(0.40625),drift(0.125)]),c(0.5),q.clone()];
            let pivot=world(local_moving,&r,&support_shift,false);
            let origin=std::array::from_fn(|axis|e("sub",vec![pivot[axis].clone(),e("add",
                (0..3).map(|k|e("mul",vec![body_r[axis][k].clone(),original_corner[k].clone()])).collect())]));
            [original_corner,[c(0.375),c(0.),c(0.25)],[c(0.125),c(0.25),c(0.375)]].map(|p|world(p,&body_r,&origin,false))
        }else{
            [[c(x),c(0.5),q.clone()],
                [c(x+0.25),c(0.5),e("add",vec![q.clone(),c(0.25)])],
                [c(x),c(0.75),e("add",vec![q,c(0.25)])]].map(|local|world(local,&body_r,&body_shift,false))
        };
        let z=[[c(0.),c(0.),c(0.)],[e("add",vec![c(2.),e("mul",vec![c(0.125),time.clone()])]),c(0.),c(0.)],
            [c(0.),c(2.),c(0.)]].map(|local|world(local,&r,&support_shift,mismatched));
        let source=[json!({"component":"rigid-carried-body","triangle":0}),json!({"component":"deforming-carried-support","triangle":0})];
        let positions=a.iter().chain(&z).enumerate().map(|(i,p)|json!({"id":i,"position":p,
            "source":{"component":source[i/3]["component"],"vertex":i%3}})).collect::<Vec<_>>();
        let anchor=[1.,0.,0.];
        let average=|f:&[[Value;3];3],k:usize|e("add",(0..3).map(|i|e("mul",vec![c(anchor[i]),f[i][k].clone()])).collect());
        let displacement=(0..3).map(|k|e("sub",vec![average(&a,k),average(&z,k)])).collect::<Vec<_>>();
        let edge=|corner:usize,k:usize|e("sub",vec![z[corner][k].clone(),z[0][k].clone()]);
        let crosses=(0..3).map(|i|{
            let j=(i+1)%3;let k=(i+2)%3;
            e("sub",vec![e("mul",vec![edge(1,j),edge(2,k)]),e("mul",vec![edge(1,k),edge(2,j)])])
        }).collect::<Vec<_>>();
        let norm=e("sqrt",vec![e("add",crosses.iter().map(|entry|e("mul",vec![entry.clone(),entry.clone()])).collect())]);
        let normal=crosses.into_iter().map(|entry|e("div",vec![entry,norm.clone()])).collect::<Vec<_>>();
        let basis=(0..2).map(|j|(0..3).map(|i|r[i][j].clone()).collect::<Vec<_>>()).collect::<Vec<_>>();
        let dot=|axis:&[Value]|e("add",(0..3).map(|k|e("mul",vec![axis[k].clone(),displacement[k].clone()])).collect());
        let law=json!({"id":"signed-rotating-surface","kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
            "expression":e("add",vec![dot(&normal),c(0.)]),"friction":{"coefficient":0.,"unit":"m",
                "basis":"orthonormal-material-displacement","compliance":0.,"residualScale":1.,"multiplierScale":1.,
                "normalVector":normal,"relativeDisplacement":displacement,"basisVectors":basis,
                "normalOffset":c(0.),"expressions":[dot(&basis[0]),dot(&basis[1])],
                "frame":if independent_pivot{json!({"schema":"asterion.native-independent-pivot-finite-impact/1","id":"signed-original-rotating-support",
                    "localNormalAxis":2,"localNormalSign":1,"worldRotationAxis":1,"bodyWorldRotationAxis":0,"firstVertexCorner":0,
                    "parameterEvidence":["signed independent original moving pivots and material"]})}else{json!({
                    "schema":if independent_axial{"asterion.native-independent-axial-finite-impact/1"}
                    else{"asterion.native-proper-carrier-finite-impact/1"},"id":"signed-original-rotating-support",
                    "localNormalAxis":2,"localNormalSign":1,"worldRotationAxis":if independent_axial{2}else{1},"parameterEvidence":["signed original support pose and material"]})},
                "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":source[0],"second":source[1],
                    "anchors":{"first":{"component":source[0]["component"],"triangle":0,"barycentric":anchor},
                        "second":{"component":source[1]["component"],"triangle":0,"barycentric":anchor}}}}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionDepth":48,"maximumExpressionNodes":16384,"maximumIterations":8,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"basisTolerance":1e-7,"pivotTolerance":1e-9,"maximumIterations":32,"multiplierTolerance":1e-9},
            "continuous":{"maximumIntervals":128,"maximumDepth":14,"minimumParameterWidth":0.00001,"scaledTolerance":1e-8,
                "allowConstantForceBallisticDiscovery":true,"allowProperCarrierFiniteImpacts":true,"allowVariableContactNormalization":true,
                "allowIndependentAxialFiniteImpacts":independent_axial,"allowIndependentPivotFiniteImpacts":independent_pivot,
                "allowPolynomialContactDiscovery":true,"maximumImpactWorkResidualJoules":1e-7,
                "automaticFiniteFaceFeatures":{"maximumPointFeatures":3,"maximumPlaneRoots":32},
                "maximumContactIsolationCells":512,"maximumContactIsolationDepth":40,"maximumContactPolynomialDegree":6},
            "collision":{"maximumVertices":6,"maximumTriangles":2,"maximumPairs":1,"maximumCoverageCells":4,
                "leafTriangles":2,"maximumIntervals":128,"maximumDepth":14,"minimumParameterWidth":0.00001,"allowBoundSurfaceContact":true}});
        let inputs=json!({"time":0.,"dt":1.25,"damping":0.,"trajectory":{"interpolation":"cubic-hermite"},
            "clock":{"start":{"numerator":0,"denominator":1},"end":{"numerator":5,"denominator":4},"units":"s"},
            "coordinateUnits":["m"],"forceUnits":["N"],"inverseMass":{"diagonal":[1.]},"forces":[-2.],
            "state":{"coordinates":[1.],"velocity":[0.]},"constraints":[law],
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
                "vertices":positions,"triangles":[{"id":0,"source":source[0],"vertices":[0,1,2],"thickness":0.},
                    {"id":1,"source":source[1],"vertices":[3,4,5],"thickness":0.}],
                "surfacePhysics":{"rigid-carried-body":{"domain":"surface"},"deforming-carried-support":{"domain":"surface"}}},
            "discoverContactImpact":{"schema":"asterion.native-initial-frictionless-contact-impact/1",
                "constraint":"signed-rotating-surface","restitution":1.,"maximumMomentumResidualNewtonSeconds":1e-7,
                "maximumNormalSpeedResidualMetresPerSecond":1e-7}});
        (program,inputs)
    }

    #[test]
    fn actual_rotating_deforming_original_face_is_hit_under_force_at_an_unscheduled_key()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let (mut program,mut input)=proper_carrier_impact_fixture(false,false,false);
        let direct=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(direct["converged"],true);
        let flights=direct["segmentFrames"].as_array().unwrap();
        assert_eq!(flights.len(),2);
        assert_eq!(flights[0]["integration"]["sourceClock"]["end"],json!({"numerator":1,"denominator":1}));
        let nomination=&flights[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(nomination["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));
        assert_eq!(nomination["actualProperCarrierPreservesWorldMetric"],true);
        assert_eq!(flights[0]["state"]["velocity"],json!([-2.]));
        let impact=&flights[1]["integration"]["initialContactImpact"];
        assert_eq!(impact["finiteImpactMetricReference"],"exact-original-proper-carrier-local-metric");
        assert_eq!(impact["exactOriginalFiniteSheetContact"],true);
        assert!((impact["actualPostImpactVelocity"][0].as_f64().unwrap()-2.).abs()<1e-7);
        assert_eq!(impact["workBalance"]["state"],"proved-to-signed-joule-tolerance");
        assert!(flights.iter().all(|row|row["continuousVerification"]["geometry"]["state"]=="proved"));
        assert!((direct["state"]["coordinates"][0].as_f64().unwrap()-0.4375).abs()<1e-7);
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(stage["state"],"yielded");
        input["frontier"]=stage["frontier"].clone();
        let done=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(done["state"],"completed");
        assert_eq!(done["solution"]["segmentFrames"],direct["segmentFrames"]);
        let (unshared,actual)=proper_carrier_impact_fixture(true,false,false);
        assert!(super::super::super::execute(&unshared,&actual,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn independent_spinning_and_drifting_original_workpieces_locate_the_finite_impact_under_load()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let (mut program,mut input)=proper_carrier_impact_fixture(false,true,false);
        let direct=super::super::super::execute(&program,&input,&mut b,&c)?;
        let flights=direct["segmentFrames"].as_array().unwrap();
        assert_eq!(flights.len(),2);
        assert_eq!(flights[0]["integration"]["sourceClock"]["end"],json!({"numerator":1,"denominator":1}));
        let found=&flights[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(found["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));
        assert_eq!(found["actualProperCarrierPreservesWorldMetric"],false);
        assert_eq!(found["independentlyRotatingOriginalOperativePoses"],true);
        assert_eq!(flights[0]["state"]["velocity"],json!([-2.]));
        let impact=&flights[1]["integration"]["initialContactImpact"];
        assert_eq!(impact["finiteImpactMetricReference"],"exact-original-independent-axial-world-metric");
        assert_eq!(impact["exactOriginalFiniteSheetContact"],true);
        assert!((impact["actualPostImpactVelocity"][0].as_f64().unwrap()-2.).abs()<1e-7);
        assert!(flights.iter().all(|row|row["continuousVerification"]["geometry"]["state"]=="proved"));
        assert!((direct["state"]["coordinates"][0].as_f64().unwrap()-0.4375).abs()<1e-7);

        program["operation"]=json!("constrained-step-stage");
        let first=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(first["state"],"yielded");
        input["frontier"]=first["frontier"].clone();
        let second=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(second["state"],"completed");
        assert_eq!(second["solution"]["segmentFrames"],direct["segmentFrames"]);

        let (mut unsigned,actual)=proper_carrier_impact_fixture(false,true,false);
        unsigned["continuous"]["allowIndependentAxialFiniteImpacts"]=Value::Bool(false);
        assert!(super::super::super::execute(&unsigned,&actual,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn terminal_rotating_impact_departure_reopens_actual_source_support_without_new_impulse()->Result<()>{
        let c=AtomicBool::new(false);
        for independent in [false,true]{
            let mut b=Budget::new(1<<29,1<<32);
            let (mut program,mut input)=proper_carrier_impact_fixture(false,independent,false);
            let key=|n,d|json!({"numerator":n,"denominator":d});
            input["dt"]=json!(1.);input["clock"]["end"]=key(1,1);
            let arrival=super::super::super::execute(&program,&input,&mut b,&c)?;
            assert_eq!(arrival["converged"],true);
            assert_eq!(arrival["state"]["coordinates"],json!([0.]));
            let terminal=&arrival["segmentFrames"][0]["integration"]["terminalContactImpact"];
            assert_eq!(terminal["terminalFlightBoundary"],true);
            assert!((arrival["state"]["velocity"][0].as_f64().unwrap()-2.).abs()<1e-7);
            assert_eq!(input["constraints"][0]["friction"]["geometryBinding"]["anchors"]["second"]["barycentric"],
                json!([1.,0.,0.]));
            input["discoverContactImpact"]=Value::Null;
            input["state"]=arrival["state"].clone();
            input["time"]=json!(1.);input["dt"]=json!(0.25);
            input["clock"]["start"]=key(1,1);input["clock"]["end"]=key(5,4);
            let departure=super::super::super::execute(&program,&input,&mut b,&c)?;
            assert_eq!(departure["converged"],true);
            assert_eq!(departure["residuals"][0]["projectionActive"],false);
            assert_eq!(departure["constraintGeneralizedImpulse"],json!([0.]));
            assert!(departure["integration"]["initialContactImpact"].is_null());
            assert!((departure["state"]["coordinates"][0].as_f64().unwrap()-0.4375).abs()<1e-7);
            assert_eq!(departure["continuousVerification"]["constraints"][0]["state"],
                "geometry-only-signed-transient-contact-template");
            let outgoing=departure["continuousVerification"]["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
            assert!(outgoing.iter().any(|cell|
                cell["classification"]=="proved-admitted-exact-separating-material-vertex-face"&&
                cell["exactZeroSheetEndpoint"]["exactFaceBarycentric"]==json!([0.5,0.25,0.25])));
            program["operation"]=json!("constrained-step-stage");
            program["forceSolve"]=json!({"maximumProjectionSweepsPerStage":4});
            let resumed=super::super::super::execute(&program,&input,&mut b,&c)?;
            assert_eq!(resumed["state"],"completed");
            assert_eq!(resumed["solution"]["continuousVerification"],departure["continuousVerification"]);
            program["operation"]=json!("constrained-step");
            input["state"]["velocity"]=json!([-2.]);
            let bad=super::super::super::execute(&program,&input,&mut b,&c);
            assert!(!bad.is_ok_and(|value|value["converged"]==true));
        }
        Ok(())
    }

    #[test]
    fn nonparallel_original_rotations_and_actual_pivot_drift_find_force_driven_finite_impact()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<33);
        let (mut program,mut input)=proper_carrier_impact_fixture(false,false,true);
        let direct=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(direct["converged"],true);
        let flight=direct["segmentFrames"].as_array().unwrap();
        assert_eq!(flight.len(),2);
        let actual=&flight[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(actual["clock"],json!({"numerator":1,"denominator":1}));
        assert_eq!(actual["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));
        assert_eq!(actual["bodyAndSupportRotationAxesAreNonparallel"],true);
        assert_eq!(actual["otherOriginalBodyCornersPositiveAtImpact"],true);
        let impulse=&flight[1]["integration"]["initialContactImpact"];
        assert_eq!(impulse["finiteImpactMetricReference"],"exact-original-independent-oblique-pivot-support-metric");
        assert!(flight.iter().all(|part|part["continuousVerification"]["geometry"]["state"]=="proved"));
        let incoming=flight[0]["continuousVerification"]["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
        assert!(incoming.iter().any(|row|row["exactZeroSheetEndpoint"]["scope"]=="analytic-independent-oblique-pivot-with-world-nonfocal-clearance"&&
            row["exactZeroSheetEndpoint"]["minimumDirectedMetricNormalRateMetresPerSecond"].as_f64().is_some_and(|v|v>0.)));
        assert!((direct["state"]["coordinates"][0].as_f64().unwrap()-0.4375).abs()<1e-7);

        program["operation"]=json!("constrained-step-stage");
        let first=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(first["state"],"yielded");
        input["frontier"]=first["frontier"].clone();
        let completed=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(completed["state"],"completed");
        assert_eq!(completed["solution"]["segmentFrames"],direct["segmentFrames"]);

        let (unsigned,mut wrong)=proper_carrier_impact_fixture(false,false,true);
        wrong["constraints"][0]["friction"]["frame"]["bodyWorldRotationAxis"]=json!(1);
        assert!(super::super::super::execute(&unsigned,&wrong,&mut b,&c).is_err());
        Ok(())
    }

    fn source_fixture()->(Value,Value){
        source_fixture_with_support_span_rate(0.125)
    }

    fn source_fixture_with_support_span_rate(rate:f64)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=json!({"op":"coordinate","index":0});
        let time=json!({"op":"time"});
        let mut vertices=Vec::new();let mut triangles=Vec::new();let mut constraints=Vec::new();let mut laws=Vec::new();
        let mut physics=serde_json::Map::new();
        for pair in 0..2{
            let offset=if pair==0{0.}else{18.};
            let face_origin=if pair==0{0.}else{40.};
            let shift=if pair==0{0.}else{-0.5};
            let vertex=[[c(offset+0.515625),c(0.5),e("add",vec![q.clone(),c(shift)])],
                [c(offset+0.765625),c(0.5),e("add",vec![q.clone(),c(1.+shift)])],
                [c(offset+0.515625),c(0.75),e("add",vec![q.clone(),c(1.+shift)])]];
            let face=[[c(face_origin),c(0.),c(0.)],
                [e("add",vec![c(face_origin+2.),e("mul",vec![c(rate),time.clone()])]),c(0.),c(0.)],
                [c(face_origin),c(2.),c(0.)]];
            let body=format!("body-{pair}");let support=format!("support-{pair}");
            physics.insert(body.clone(),json!({"domain":"surface"}));
            physics.insert(support.clone(),json!({"domain":"surface"}));
            for (p,point) in vertex.iter().chain(&face).enumerate(){
                vertices.push(json!({"id":pair*6+p,"position":point,"source":{"component":if p<3{&body}else{&support}}}));
            }
            let first=json!({"component":body,"triangle":0});let second=json!({"component":support,"triangle":0});
            for (side,row) in [&first,&second].into_iter().enumerate(){
                let at=pair*6+side*3;
                triangles.push(json!({"id":pair*2+side,"source":row,"vertices":[at,at+1,at+2],"thickness":0.}));
            }
            let nominal=[1.,0.,0.];
            let weighted=|f:&[[Value;3];3],k:usize|e("add",(0..3).map(|i|
                e("mul",vec![c(nominal[i]),f[i][k].clone()])).collect());
            let signed=(0..3).map(|k|e("sub",vec![weighted(&vertex,k),weighted(&face,k)])).collect::<Vec<_>>();
            let edge=|i:usize,k:usize|e("sub",vec![face[i][k].clone(),face[0][k].clone()]);
            let cross=(0..3).map(|k|{
                let (i,j)=((k+1)%3,(k+2)%3);
                e("sub",vec![e("mul",vec![edge(1,i),edge(2,j)]),e("mul",vec![edge(1,j),edge(2,i)])])
            }).collect::<Vec<_>>();
            let norm=e("sqrt",vec![e("add",cross.iter().map(|n|e("mul",vec![n.clone(),n.clone()])).collect())]);
            let normal=cross.into_iter().map(|n|e("div",vec![n,norm.clone()])).collect::<Vec<_>>();
            let basis=[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]];
            let dot=|axes:&[Value]|e("add",(0..3).map(|k|e("mul",vec![axes[k].clone(),signed[k].clone()])).collect());
            let id=format!("signed-{pair}");
            constraints.push(json!({"id":id,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
                "expression":e("add",vec![dot(&normal),c(0.)]),
                "friction":{"coefficient":0.,"unit":"m","basis":"orthonormal-material-displacement","compliance":0.,
                    "residualScale":1.,"multiplierScale":1.,"frame":"native-material","normalOffset":c(0.),
                    "normalVector":normal,"relativeDisplacement":signed,"basisVectors":basis,
                    "expressions":[dot(&basis[0]),dot(&basis[1])],
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":first,"second":second,
                        "anchors":{"first":{"component":body,"triangle":0,"barycentric":nominal},
                            "second":{"component":support,"triangle":0,"barycentric":nominal}}}}}));
            laws.push(json!({"constraint":id,"restitution":1.}));
        }
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
            "operation":"constrained-step","maximumExpressionDepth":32,"maximumExpressionNodes":4096,
            "maximumIterations":4,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":32,"multiplierTolerance":1e-9},
            "continuous":{"maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":0.0001,"scaledTolerance":1e-8,
                "allowVariableContactNormalization":true,"allowPolynomialContactDiscovery":true,
                "automaticFiniteFaceFeatures":{"maximumPointFeatures":6,"maximumPlaneRoots":32},
                "maximumContactIsolationCells":512,"maximumContactIsolationDepth":40,"maximumContactPolynomialDegree":6},
            "collision":{"maximumVertices":12,"maximumTriangles":4,"maximumPairs":6,"maximumCoverageCells":16,
                "leafTriangles":2,"maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":0.0001,
                "allowBoundSurfaceContact":true}});
        let inputs=json!({"dt":1.,"time":0.,"damping":0.,"clock":{"start":start,"end":end,"units":"s"},
            "coordinateUnits":["m"],"forceUnits":["N"],"forces":[0.],"inverseMass":{"diagonal":[1.]},
            "state":{"coordinates":[1.],"velocity":[-2.]},"trajectory":{"interpolation":"cubic-hermite"},
            "discoverContactImpact":{"schema":"asterion.native-initial-frictionless-impact-manifold/1","contacts":laws,
                "maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
                "vertices":vertices,"surfacePhysics":physics,"triangles":triangles},
            "constraints":constraints});
        (program,inputs)
    }


    #[test]
    fn later_irrational_root_on_first_original_corner_cannot_mask_earlier_exact_second_corner()->Result<()>{
        let (program,input)=source_fixture_with_support_span_rate(0.);
        let start=&input["clock"]["start"];let end=&input["clock"]["end"];
        let hit=json!({"numerator":1,"denominator":2});
        let source=&input["constraints"][0];let request=&input["discoverContactImpact"]["contacts"][0];
        let mut geometry=input["collisionGeometry"].clone();
        let e=|value:f64|json!({"op":"constant","value":value});
        let tx=json!({"op":"time"});
        let q=json!({"op":"coordinate","index":0});
        // All three original corners start above the support. Corner 0
        // crosses at sqrt(1/2), corner 1 at 1/2, and corner 2 at the end.
        geometry["vertices"][0]["position"][0]=e(0.25);
        geometry["vertices"][0]["position"][2]=json!({"op":"sub","args":[e(0.5),{"op":"mul","args":[tx,tx]}]});
        geometry["vertices"][1]["position"][0]=e(0.5);
        geometry["vertices"][1]["position"][2]=q.clone();
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<28,1<<34);
        let mut discover=|geometry:&Value|{
            let mut roots=32;
            nearest_feature(request,source,geometry,&program,&input["state"],
                &[0.],&[],[start,end],[32,4096],(512,40,6),&mut roots,false,false,&mut b,&cancel)
        };
        let event=discover(&geometry)?.ok_or("earlier exact original finite vertex contact")?;
        assert_eq!(event.clock,hit);
        assert_eq!(event.witness["actualFirstVertexCorner"],1);
        assert_eq!(event.witness["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));

        geometry["vertices"][0]["position"][2]["args"][0]=e(0.125);
        let error=discover(&geometry).err().ok_or("earlier unresolved original root was silently skipped")?;
        assert!(is_unrepresentable_contact_clock(error.as_ref()));

        geometry["vertices"][0]["position"][0]=e(0.25);
        geometry["vertices"][0]["position"][2]=q;
        let error=discover(&geometry).err().ok_or("tied original finite contacts were silently allocated")?;
        assert!(error.to_string().contains("simultaneous distinct finite impact features"));

        // The same-clock pair is irrelevant when the third original
        // corner has an independently witnessed earlier boundary.
        let late=json!({"op":"sub","args":[e(0.75),{"op":"time"}]});
        geometry["vertices"][0]["position"][2]=late.clone();
        geometry["vertices"][1]["position"][2]=late;
        geometry["vertices"][2]["position"][2]=json!({"op":"coordinate","index":0});
        let event=discover(&geometry)?.ok_or("later tied pair masked earliest exact original corner")?;
        assert_eq!(event.clock,hit);
        assert_eq!(event.witness["actualFirstVertexCorner"],2);
        Ok(())
    }

    #[test]
    fn configuration_drift_finite_contact_uses_the_total_original_force()->Result<()>{
        let cancel=AtomicBool::new(false);
        let (mut program,mut inputs)=source_fixture();
        inputs.as_object_mut().unwrap().remove("inverseMass");
        inputs["massMatrix"]=json!({"entries":[[{"op":"add","args":[2.,
            {"op":"mul","args":[0.5,{"op":"coordinate","index":0}]}]}]]});
        inputs["stateScale"]=json!([1.,1.]);
        inputs["forceScale"]=json!([1.]);
        program["forceSolve"]=json!({"maximumIterations":32,"residualTolerance":1e-9,"relaxation":1.});
        program["continuous"]["allowConfigurationDependentContactDiscovery"]=json!(true);
        // dM/dq=1/2, so the reaction-free Euler-Lagrange demand is
        // (1/4) v² = 1 N on both sides of the perfectly elastic impact.
        // Two legal decompositions of the very same force must agree.
        let mut baseline=None;
        for (constant,dynamic) in [(0.,1.),(2.,-1.)]{
            inputs["forces"]=json!([constant]);
            inputs["forceExpressions"]=json!([dynamic]);
            let found=super::super::super::execute(&program,&inputs,&mut Budget::new(1<<28,1<<34),&cancel)?;
            let frames=found["segmentFrames"].as_array().ok_or("actual configuration-dependent finite contact frames")?;
            assert_eq!(frames.len(),2);
            assert_eq!(frames[0]["integration"]["sourceClock"]["end"],json!({"numerator":1,"denominator":2}));
            assert_eq!(frames[0]["integration"]["independentlyReboundFiniteContactFeatures"][0]["constraint"],"signed-0");
            assert!(frames.iter().all(|frame|frame["integration"]["configurationDependentFreeFlight"]["wholeIntervalCovered"]==true));
            assert_eq!(frames[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([2.]));
            if let Some(state)=&baseline{assert_eq!(&found["state"],state);}else{baseline=Some(found["state"].clone());}
        }
        // Incorrect total force must still fail whole-flight verification.
        inputs["forceExpressions"]=json!([0.]);
        assert!(super::super::super::execute(&program,&inputs,&mut Budget::new(1<<28,1<<34),&cancel).is_err());
        Ok(())
    }

    #[test]
    fn actual_deforming_face_rebinds_its_interior_and_ignores_outside_plane_pass_under_direct_and_staged_motion()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut program,mut inputs)=source_fixture();
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["velocity"],json!([2.]));
        let pieces=direct["segmentFrames"].as_array().unwrap();assert_eq!(pieces.len(),2);
        let finite=&pieces[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(finite["constraint"],"signed-0");
        assert_eq!(finite["clock"],json!({"numerator":1,"denominator":2}));
        assert_eq!(finite["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));
        assert_eq!(pieces[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([2.]));
        assert!(pieces.iter().all(|piece|piece["continuousVerification"]["geometry"]["state"]=="proved"));
        program["operation"]=json!("constrained-step-stage");
        let first=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(first["state"],"yielded");
        inputs["frontier"]=first["frontier"].clone();
        let done=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(done["state"],"completed");
        assert_eq!(done["solution"]["segmentFrames"],direct["segmentFrames"]);
        let mut fabricated=inputs.clone();
        fabricated["frontier"]["frames"][0]["integration"]["independentlyReboundFiniteContactFeatures"][0]
            ["actualSecondFaceWeights"]=json!([1.,0.,0.]);
        assert!(super::super::super::execute(&program,&fabricated,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn original_configuration_rational_surface_hits_and_reopens_only_when_every_divisor_is_proved()->Result<()>{
        let (mut program,mut input)=source_fixture();
        fn specialize_geometry(value:&mut Value,offset:f64){
            if value["op"]=="coordinate"&&value["index"]==0{
                // The actual body traverses z=q/(1+q²), not a sampled
                // straight approximation to that configuration law.
                let q=std::mem::take(value);
                *value=json!({"op":"div","args":[q,{"op":"add","args":[offset,{"op":"mul","args":[q,q]}]}]});
                return;
            }
            match value{
                Value::Array(rows)=>for row in rows{specialize_geometry(row,offset);},
                Value::Object(rows)=>for row in rows.values_mut(){specialize_geometry(row,offset);},
                _=>(),
            }
        }
        let geometry=&mut input["collisionGeometry"];
        geometry["vertices"].as_array_mut().unwrap().truncate(6);
        geometry["triangles"].as_array_mut().unwrap().truncate(2);
        geometry["surfacePhysics"].as_object_mut().unwrap().retain(|id,_|id.ends_with("-0"));
        input["constraints"].as_array_mut().unwrap().truncate(1);
        input["discoverContactImpact"]=json!({"schema":"asterion.native-initial-frictionless-contact-impact/1","constraint":"signed-0",
            "restitution":1.,"maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8});
        let mut pole=input.clone();
        for key in ["collisionGeometry","constraints"]{
            specialize_geometry(&mut input[key],1.);
            specialize_geometry(&mut pole[key],0.);
        }
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<34);
        let direct=super::super::super::execute(&program,&input,&mut b,&c)?;
        let segments=direct["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual original rational flight cells")?;
        assert!(segments.iter().all(|cell|cell["continuousVerification"]["geometry"]["state"]=="proved"));
        let hit=&segments[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(hit["clock"],json!({"numerator":1,"denominator":2}));
        assert_eq!(hit["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));
        assert_eq!(segments[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([2.]));
        assert!(super::super::super::execute(&program,&pole,&mut b,&c).is_err());
        program["operation"]=json!("constrained-step-stage");
        let yielded=super::super::super::execute(&program,&input,&mut b,&c)?;
        input["frontier"]=yielded["frontier"].clone();
        let recovered=super::super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(recovered["solution"]["segmentFrames"],direct["segmentFrames"]);
        Ok(())
    }

    fn edge_workflow_fixture()->(Value,Value){edge_workflow_fixture_with_slip(false)}
    fn edge_workflow_fixture_with_slip(coulomb:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=json!({"op":"coordinate","index":0});
        let time=json!({"op":"time"});
        let ax=e("add",vec![c(1.),e("mul",vec![c(0.25),time.clone()])]);
        let by=e("add",vec![c(1.),e("mul",vec![c(0.125),time])]);
        let shift=|x:Value|if coulomb{e("add",vec![x,json!({"op":"coordinate","index":1})])}else{x};
        let a=[[shift(e("neg",vec![ax.clone()])),c(0.),q.clone()],
            [shift(ax),c(0.),q.clone()],[shift(c(0.)),c(0.),e("add",vec![q,c(1.)])]];
        let z=[[c(0.),e("neg",vec![by.clone()]),c(0.)],[c(0.),by,c(0.)],[c(0.),c(0.),c(-1.)]];
        let (mut program,mut inputs)=source_fixture();
        program["continuous"]["automaticFiniteFaceFeatures"]["maximumEdgePairs"]=json!(9);
        let id=json!({"component":"body-0","triangle":0});let face=json!({"component":"support-0","triangle":0});
        inputs["collisionGeometry"]["vertices"]=json!(a.iter().chain(&z).enumerate().map(|(i,p)|json!({
            "id":i,"position":p,"source":{"component":if i<3{"body-0"}else{"support-0"}}})).collect::<Vec<_>>());
        inputs["collisionGeometry"]["triangles"]=json!([{"id":0,"source":id,"vertices":[0,1,2],"thickness":0.},
            {"id":1,"source":face,"vertices":[3,4,5],"thickness":0.}]);
        inputs["collisionGeometry"]["surfacePhysics"]=json!({"body-0":{"domain":"surface"},"support-0":{"domain":"surface"}});
        let mut original=inputs["constraints"][0].clone();
        let delta=|i:usize,k:usize|e("sub",vec![z[i][k].clone(),z[0][k].clone()]);
        let xyz=(0..3).map(|k|{let (i,j)=((k+1)%3,(k+2)%3);
            e("sub",vec![e("mul",vec![delta(1,i),delta(2,j)]),e("mul",vec![delta(1,j),delta(2,i)])])
        }).collect::<Vec<_>>();
        let norm=e("sqrt",vec![e("add",xyz.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
        let normal=xyz.into_iter().map(|v|e("div",vec![v,norm.clone()])).collect::<Vec<_>>();
        let a_point=|p:&[[Value;3];3],k:usize|e("add",(0..3).map(|i|
            e("mul",vec![c(if i==0{1.}else{0.}),p[i][k].clone()])).collect());
        let signed=(0..3).map(|k|e("sub",vec![a_point(&a,k),a_point(&z,k)])).collect::<Vec<_>>();
        let dot=|x:&[Value]|e("add",(0..3).map(|k|e("mul",vec![x[k].clone(),signed[k].clone()])).collect());
        let basis=[[c(0.),c(1.),c(0.)],[c(0.),c(0.),c(-1.)]];
        original["expression"]=e("add",vec![dot(&normal),c(0.)]);
        original["friction"]["normalVector"]=json!(normal);
        original["friction"]["basisVectors"]=json!(basis);
        original["friction"]["expressions"]=json!([dot(&basis[0]),dot(&basis[1])]);
        original["friction"]["relativeDisplacement"]=json!(signed);
        if coulomb{original["friction"]["coefficient"]=json!(0.5);}
        inputs["constraints"]=json!([original]);
        inputs["discoverContactImpact"]=json!({"schema":"asterion.native-initial-frictionless-contact-impact/1","constraint":"signed-0",
            "restitution":1.,"maximumMomentumResidualNewtonSeconds":1e-8,"maximumNormalSpeedResidualMetresPerSecond":1e-8});
        if coulomb{
            program["continuous"]["automaticFiniteFaceFeatures"]["allowCoulombMovingEdgeImpacts"]=json!(true);
            inputs["coordinateUnits"]=json!(["m","m"]);inputs["forceUnits"]=json!(["N","N"]);inputs["forces"]=json!([0.,0.]);
            inputs["inverseMass"]=json!({"diagonal":[1.,1.]});
            inputs["state"]=json!({"coordinates":[1.,-0.5],"velocity":[-2.,1.]});
            inputs["discoverContactImpact"]["schema"]=json!("asterion.native-initial-coulomb-contact-impact/1");
        }
        (program,inputs)
    }

    #[test]
    fn actual_deforming_crossed_edges_execute_original_inward_impulse_and_reopen_staged_edge_witness()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut program,mut inputs)=edge_workflow_fixture();
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["state"]["velocity"],json!([2.]));
        let pieces=direct["segmentFrames"].as_array().unwrap();assert_eq!(pieces.len(),2);
        let feature=&pieces[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(feature["originalMovingEdgeStarts"],json!([0,0]));
        assert_eq!(feature["exactMaterialWeights"],json!([[0.5,0.5,0.],[0.5,0.5,0.]]));
        assert_eq!(feature["clock"],json!({"numerator":1,"denominator":2}));
        assert_eq!(pieces[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([2.]));
        for (i,piece) in pieces.iter().enumerate(){
            let geometry=&piece["continuousVerification"]["geometry"];
            assert_eq!(geometry["state"],"proved");
            assert!(geometry["pairs"][0]["intervals"].as_array().unwrap().iter().any(|cell|
                cell["exactZeroSheetEdgeEndpoint"]["atInitialBoundary"]==(i!=0)));
        }
        let mut disabled=program.clone();
        disabled["continuous"]["automaticFiniteFaceFeatures"].as_object_mut().unwrap().remove("maximumEdgePairs");
        assert!(super::super::super::execute(&disabled,&inputs,&mut b,&cancel).is_err());
        program["operation"]=json!("constrained-step-stage");
        let yielded=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(yielded["state"],"yielded");
        inputs["frontier"]=yielded["frontier"].clone();
        let resumed=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(resumed["state"],"completed");
        assert_eq!(resumed["solution"]["segmentFrames"],direct["segmentFrames"]);
        let mut corrupt=inputs.clone();
        corrupt["frontier"]["frames"][0]["integration"]["independentlyReboundFiniteContactFeatures"][0]
            ["orientation"]=json!(-1);
        assert!(super::super::super::execute(&program,&corrupt,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn original_reciprocal_vertex_hits_a_moving_first_face_and_reopens_under_original_authority()->Result<()>{
        let (mut program,mut inputs)=edge_workflow_fixture();
        let k=|v:f64|json!({"op":"constant","value":v});
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let height=json!({"op":"coordinate","index":0});
        // The large descending plate's own 3 vertices never hit the
        // narrow upright stationary wedge. Its original reciprocal tip
        // hits inside the moving plate, which is wound downward.
        let first=[[k(0.),k(0.),height.clone()],[k(0.),k(2.),height.clone()],[k(2.),k(0.),height]];
        let second=[[k(0.5),k(0.5),k(0.)],[k(0.5),k(0.25),k(-1.)],[k(0.5),k(0.75),k(-1.)]];
        for (i,p) in first.iter().chain(&second).enumerate(){inputs["collisionGeometry"]["vertices"][i]["position"]=json!(p);}
        let edge=|i:usize,j:usize|e("sub",vec![second[i][j].clone(),second[0][j].clone()]);
        let cross=(0..3).map(|k|{
            let (i,j)=((k+1)%3,(k+2)%3);
            e("sub",vec![e("mul",vec![edge(1,i),edge(2,j)]),e("mul",vec![edge(1,j),edge(2,i)])])
        }).collect::<Vec<_>>();
        let norm=e("sqrt",vec![e("add",cross.iter().map(|x|e("mul",vec![x.clone(),x.clone()])).collect())]);
        let normal=cross.into_iter().map(|x|e("div",vec![x,norm.clone()])).collect::<Vec<_>>();
        let point=|face:&[[Value;3];3],j:usize|e("add",(0..3).map(|i|
            e("mul",vec![k(if i==0{1.}else{0.}),face[i][j].clone()])).collect());
        let delta=(0..3).map(|j|e("sub",vec![point(&first,j),point(&second,j)])).collect::<Vec<_>>();
        let tangent=[[k(0.),k(1.),k(0.)],[k(0.),k(0.),k(1.)]];
        let dot=|axes:&[Value]|e("add",(0..3).map(|i|e("mul",vec![axes[i].clone(),delta[i].clone()])).collect());
        let expression=e("add",vec![dot(&normal),k(0.)]);
        let tangents=[dot(&tangent[0]),dot(&tangent[1])];
        let row=&mut inputs["constraints"][0];row["expression"]=expression;
        row["friction"]["normalVector"]=json!(normal);row["friction"]["relativeDisplacement"]=json!(delta);
        row["friction"]["basisVectors"]=json!(tangent);row["friction"]["expressions"]=json!(tangents);
        inputs["state"]=json!({"coordinates":[2.],"velocity":[-4.]});
        let config=program["continuous"]["automaticFiniteFaceFeatures"].as_object_mut().unwrap();
        config.remove("maximumEdgePairs");config.insert("allowReciprocalVertexFace".into(),json!(true));
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<33);
        let direct=super::super::super::execute(&program,&inputs,&mut b,&c)?;
        let pieces=direct["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual original reciprocal flight cells")?;
        assert!(pieces.iter().all(|v|v["continuousVerification"]["geometry"]["state"]=="proved"));
        let hit=&pieces[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(hit["reciprocalOriginalVertexFace"],true);
        assert_eq!(hit["constraint"],"signed-0");
        assert_eq!(hit["first"]["component"],"support-0");
        assert_eq!(hit["second"]["component"],"body-0");
        assert_eq!(hit["clock"],json!({"numerator":1,"denominator":2}));
        assert_eq!(hit["actualSecondFaceWeights"],json!([0.5,0.25,0.25]));
        assert_eq!(pieces[1]["integration"]["initialContactImpact"]["actualPostImpactVelocity"],json!([4.]));
        let mut bad=program.clone();bad["continuous"]["automaticFiniteFaceFeatures"]["maximumPointFeatures"]=json!(3);
        assert!(super::super::super::execute(&bad,&inputs,&mut b,&c).is_err());
        bad=program.clone();bad["continuous"]["automaticFiniteFaceFeatures"]["allowReciprocalVertexFace"]=json!(false);
        assert!(super::super::super::execute(&bad,&inputs,&mut b,&c).is_err());
        program["operation"]=json!("constrained-step-stage");
        let yielded=super::super::super::execute(&program,&inputs,&mut b,&c)?;
        inputs["frontier"]=yielded["frontier"].clone();
        let resumed=super::super::super::execute(&program,&inputs,&mut b,&c)?;
        assert_eq!(resumed["solution"]["segmentFrames"],direct["segmentFrames"]);
        Ok(())
    }

    #[test]
    fn exact_crossing_coulomb_uses_actual_edge_material_frame_without_incoming_or_outgoing_drag()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<33);
        let (mut program,mut inputs)=edge_workflow_fixture_with_slip(true);
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        let pieces=direct["segmentFrames"].as_array().filter(|v|v.len()==2).ok_or("actual original crossed-edge flight cells")?;
        assert_eq!(pieces[0]["state"]["velocity"],json!([-2.,1.]));
        assert_eq!(pieces[1]["state"]["velocity"],json!([2.,0.]));
        assert!(pieces.iter().all(|p|p["continuousVerification"]["geometry"]["state"]=="proved"&&
            p["constraintGeneralizedImpulse"]==json!([0.,0.])));
        let impact=&pieces[1]["integration"]["initialContactImpact"];
        assert_eq!(impact["impulseNewtonSeconds"],4.);
        assert_eq!(impact["coulombTangentialImpulse"]["kind"],"sticking");
        assert_eq!(impact["coulombTangentialImpulse"]["actualTangentImpulseNewtonSeconds"],json!([-1.,0.]));
        let original=&pieces[0]["integration"]["independentlyReboundFiniteContactFeatures"][0];
        assert_eq!(original["instantaneousOriginalEdgeCoulombFrame"],true);
        assert_eq!(original["exactMaterialWeights"],json!([[0.5,0.5,0.],[0.5,0.5,0.]]));
        let mut denied=program.clone();denied["continuous"]["automaticFiniteFaceFeatures"]["allowCoulombMovingEdgeImpacts"]=json!(false);
        assert!(super::super::super::execute(&denied,&inputs,&mut b,&cancel).is_err());
        program["operation"]=json!("constrained-step-stage");
        let yielded=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        inputs["frontier"]=yielded["frontier"].clone();
        let mut forged=inputs.clone();
        forged["frontier"]["frames"][0]["integration"]["independentlyReboundFiniteContactFeatures"][0]
            ["instantaneousOriginalEdgeCoulombFrame"]=json!(false);
        assert!(super::super::super::execute(&program,&forged,&mut b,&cancel).is_err());
        let resumed=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(resumed["solution"]["segmentFrames"],direct["segmentFrames"]);
        Ok(())
    }

}

fn rebound_edge(source:&Value,geometry:&Value,material:Corners<'_>,proved:super::super::edge_impact_binding::Witness,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use super::super::edge_impact_binding;
    let delta=displacement_between(material,proved.weights,b,c)?;
    let normal=edge_impact_binding::normalized(material,proved.binding,b,c)?;
    let normal_projection=projected(&normal,&delta,b,c)?;
    let mutable_offset=constant(0.,b)?;
    let equation=arithmetic("add",vec![normal_projection,mutable_offset],b)?;
    let mut actual=copy(source,b,c)?;
    let law=&mut actual["friction"];
    if real(&law["coefficient"])? > 0.{
        law["basisVectors"]=edge_impact_binding::tangents(material,proved.binding,&normal,b,c)?;
        law["frame"]=json!({"schema":edge_impact_binding::TANGENT_FRAME,
            "transport":"project-material-slip-only-at-exact-original-crossing"});
    }
    let terms=law["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual original material tangent contract")?;
    let tangents=[projected(&terms[0],&delta,b,c)?,projected(&terms[1],&delta,b,c)?];
    law["normalVector"]=normal;
    law["relativeDisplacement"]=Value::Array(delta);
    law["expressions"]=Value::Array(Vec::from(tangents));
    law["geometryBinding"]["normal"]=json!(edge_impact_binding::MOVING_EDGE_NORMAL);
    law["geometryBinding"]["firstEdgeStart"]=json!(proved.binding.starts[0]);
    law["geometryBinding"]["secondEdgeStart"]=json!(proved.binding.starts[1]);
    law["geometryBinding"]["orientation"]=json!(proved.binding.sign);
    law["geometryBinding"]["anchors"]["first"]["barycentric"]=json!(proved.weights[0]);
    law["geometryBinding"]["anchors"]["second"]["barycentric"]=json!(proved.weights[1]);
    actual["expression"]=equation;
    if !super::super::friction::independently_admits_boundary(&actual,geometry,b,c)?{
        return Err("E_BINDING: original finite edge normal and contact law did not independently reopen".into());
    }
    Ok(actual)
}

#[allow(clippy::too_many_arguments)]
fn edge_feature<'a>(request:&'a Value,source:&Value,geometry:&Value,material:Corners<'_>,program:&Value,preview:&Value,
    acceleration:&[f64],jerk:&[f64],clock:[&Value;2],limits:[usize;2],plan:(usize,usize,usize),
    roots:&mut usize,starts:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Option<Feature<'a>>>{
    use super::super::edge_impact_binding;
    let old_binding=&source["friction"]["geometryBinding"];
    let [i,j]=starts;
    let prefix=clock[1];
    // The scan admits temporary workspace. resolve_features retains
    // and charges the chosen witness, not discarded edge candidates.
    b.with_live_scope(|b|->Result<Option<Feature<'a>>>{
        b.reserve(98304)?;
        let equation=edge_impact_binding::crossing_polynomial_source(material,[i,j],b,c)?;
        let origin=cycle::rational(clock[0])?;
        let mut visited=0usize;
        // Do not divide by the moving cross product during isolation.
        // Nonparallel finite support and its proper signed orientation
        // are established later over the actual physical edge pair.
        let original=match along_jets(&equation,preview,acceleration,jerk,[2,6],Some(origin),limits,plan.2,0,&mut visited,b,c){
            Ok(poly)=>poly,
            Err(error) if variable_divisor(error.as_ref())=>rational_flight::Flight{
                preview,acceleration,jerk,clock:[clock[0],prefix],origin,limits,partition:plan}.numerator(&equation,b,c)?,
            Err(error)=>return Err(error),
        };
        let mut remaining=original.clone();
        let start_order=remaining.iter().position(|v|v.sign()!=Sign::NoSign);
        let Some(start_order)=start_order else{return Ok(None);};
        remaining.rotate_left(start_order);
        while degree(&remaining)>0{
            b.charge(512,c)?;
            if remaining[0].sign()==Sign::Minus{for coefficient in &mut remaining{*coefficient=-std::mem::take(coefficient);}}
            let Some(at)=b.with_live_scope(|b|polynomial_clock(clock[0],prefix,remaining.clone(),plan.0,plan.1,b,c))?
                else{return Ok(None);};
            *roots=roots.checked_sub(1).ok_or("E_LIMIT: signed original moving edge pole-root grant exhausted")?;
            let (t,d)=time_offset(clock[0],&at)?;
            let rate=derivative_sign(&original,&t,&d,b,c)?;
            if rate!=Sign::NoSign{
                let (q,time)=native_exact_pose(preview,acceleration,jerk,clock[0],&at,b,c)?;
                b.reserve(bytes(q.len(),8)?)?;
                let zeros=vec![0.;q.len()];
                let state=super::super::expression::State{coordinates:&q,velocity:&zeros,time:Some(time)};
                let a=source_triangle(material[0],state,program,b,c)?;
                let z=source_triangle(material[1],state,program,b,c)?;
                let inward_orientation=if rate==Sign::Minus{1}else{-1};
                if let Some(proved)=edge_impact_binding::exact_witness_with_orientation(a,z,[i,j],Some(inward_orientation),b,c)?{
                    let constraint=rebound_edge(source,geometry,material,proved,b,c)?;
                    let mut witness=json!({"constraint":request["constraint"],"clock":at,
                        "first":old_binding["first"],"second":old_binding["second"],
                        "originalMovingEdgeStarts":proved.binding.starts,"orientation":proved.binding.sign,
                        "exactMaterialWeights":proved.weights,"strictInteriorBothFiniteEdges":true,
                        "originalOpenTriangleSidesStrictlyOpposed":true,"originalSourceVerticesReopenedExactly":true});
                    if constraint["friction"]["frame"]["schema"]==edge_impact_binding::TANGENT_FRAME{
                        witness["instantaneousOriginalEdgeCoulombFrame"]=json!(true);
                    }
                    return Ok(Some(Feature{clock:at,request,constraint,witness}));
                }
                // An unsupported line root cannot authorize an event.
                // Independent whole-scene flight coverage still runs
                // before any later event or event-free result publishes.
            }
            let factor=RationalGap::sparse([(0,-t),(1,d)],BigInt::from(1u8)).numerators;
            remaining=positive_divisor_quotient(&remaining,&factor,b,c)?
                .ok_or("E_INVARIANT: actual moving edge plane root failed exact positive deflation")?;
        }
        Ok(None)
    })
}

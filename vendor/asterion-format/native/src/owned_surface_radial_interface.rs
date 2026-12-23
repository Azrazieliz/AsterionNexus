//! An enrolled static shaft/sleeve interface uses actual geometric separation,
//! not authored radii or an unverified tessellation. The same predicate
//! observes the native surface and separately reopened world-root triangles.
use super::*;
use crate::owned_mechanics::interval::{self,Range};

fn sum_dot(a:[Range;3],z:[Range;3])->Range{
    (0..3).fold(Range::exact(0.),|value,k|value.add(a[k].mul(z[k])))
}
fn project(point:[Range;3],axis:[Range;3],axis_square:Range)->[Range;3]{
    let t=sum_dot(point,axis).div(axis_square);
    std::array::from_fn(|k|point[k].sub(axis[k].mul(t)))
}
fn representative(value:Range)->f64{value.low*0.5+value.high*0.5}
fn minimum_support(triangle:[[Range;3];3],axis:[Range;3],axis_square:Range,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    // Obtain a candidate separating vector from closest edge points of
    // the projected triangle. Candidate arithmetic does not establish a
    // bound; the independent dual inequality below does.
    let points=triangle.map(|row|row.map(representative));
    let mut best=[0.;3];let mut best_squared=f64::INFINITY;
    for i in 0..3{
        let a=points[i];let edge=sub(points[(i+1)%3],a);let extent=dot(edge,edge);
        let t=if extent>0.{(-dot(a,edge)/extent).clamp(0.,1.)}else{0.};
        let candidate=add(a,scale(edge,t));let distance=dot(candidate,candidate);
        if distance<best_squared{best=candidate;best_squared=distance;}
    }
    let direction=project(best.map(Range::exact),axis,axis_square);
    let square=(0..3).fold(Range::exact(0.),|sum,k|sum.add(direction[k].square()));
    let norm=interval::sqrt_range(square,b,c)?;
    if !norm.defined||norm.low<=0.{return Ok(0.);}
    let lower=triangle.into_iter().map(|vertex|sum_dot(vertex,direction).div(norm))
        .try_fold(f64::INFINITY,|lower,s|if s.defined{Ok(lower.min(s.low))}else{
            Err("E_NUMERIC: directed radial support projection")
        })?;
    Ok(lower.max(0.))
}

pub(super) type TriangleSource<'a> = dyn FnMut([Point;3],&str,&mut Budget)->Result<()> + 'a;
type WorldKey=[u64;3];
fn key(p:Point)->WorldKey{p.map(|v|if v==0.{0}else{v.to_bits()})}
fn point(k:WorldKey)->Point{k.map(f64::from_bits)}

pub(super) fn circle(points:&[Point],tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<(Point,Point,f64,f64)>{
    if points.len()<3{return Err("E_EVIDENCE: independently observed native ring needs three noncollinear points".into());}
    let start=points[0];
    let mut along=[0.;3];let mut extent=0f64;
    for &p in points{
        b.charge(32,c)?;
        let d=sub(p,start);let square=dot(d,d);
        if square>extent{extent=square;along=d;}
    }
    let mut across=[0.;3];let mut area=[0.;3];let mut best=0f64;
    for &p in points{
        b.charge(48,c)?;
        let d=sub(p,start);let v=cross(along,d);let square=dot(v,v);
        if square>best{best=square;across=d;area=v;}
    }
    if !best.is_finite()||best<=0.{return Err("E_EVIDENCE: actual observed ring spans no plane".into());}
    let center=add(start,scale(add(scale(cross(across,area),extent),scale(cross(area,along),dot(across,across))),0.5/best));
    let normal=scale(area,1./libm::sqrt(best));
    let radius=length(sub(start,center));
    if center.into_iter().any(|v|!v.is_finite())||!radius.is_finite()||radius<=0.{
        return Err("E_NUMERIC: finite measured ring circle".into());
    }
    let normal=normal.map(Range::exact);
    let square=sum_dot(normal,normal);
    let normal_length=interval::sqrt_range(square,b,c)?;
    if !normal_length.defined||normal_length.low<=0.{return Err("E_NUMERIC: directed measured rim normal".into());}
    let mut worst=0f64;
    for &p in points{
        b.charge(96,c)?;
        let offset=std::array::from_fn(|k|Range::exact(p[k]).sub(Range::exact(center[k])));
        let height=sum_dot(offset,normal).div(normal_length);
        let radial=project(offset,normal,square);
        let distance=interval::sqrt_range((0..3).fold(Range::exact(0.),|sum,k|sum.add(radial[k].square())),b,c)?;
        let delta=distance.sub(Range::exact(radius));
        if !delta.defined||!height.defined{return Err("E_NUMERIC: directed measured ring support".into());}
        worst=worst.max(height.low.abs().max(height.high.abs()).max(delta.low.abs()).max(delta.high.abs()));
        if worst>tolerance{return Err("E_EVIDENCE: actual whole native ring does not fit its signed circle bound".into());}
    }
    Ok((center,normal.map(representative),radius,worst))
}

fn rings(scope:&Value,gauge:Point,mut triangles:impl FnMut(&mut TriangleSource<'_>,&mut Budget)->Result<()>,
    maximum:usize,used:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<(Point,Point,Value)>{
    let pairs=array(&scope["rings"])?;
    if pairs.len()!=3{return Err("E_SCOPE: two original ring fits and one excluded ring observation".into());}
    let mut requested=BTreeMap::<[&str;2],usize>::new();
    let mut labels=BTreeSet::<&str>::new();
    for (i,row) in pairs.iter().enumerate(){
        let a=row["firstFaceLabel"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact measured ring label")?;
        let z=row["secondFaceLabel"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact measured peer ring label")?;
        if a==z||requested.insert([a.min(z),a.max(z)],i).is_some(){
            return Err("E_BINDING: distinct native measured ring boundaries".into());
        }
        labels.insert(a);labels.insert(z);
    }
    let tolerance=positive(&scope["maximumRingResidualMetres"])?;
    let min_axis=positive(&scope["minimumCentreSeparationMetres"])?;
    let sine=positive(&scope["maximumAxisNormalSine"])?;
    if sine>=1.{return Err("E_SCOPE: meaningful native ring alignment bound".into());}
    let mut paired=BTreeMap::<[WorldKey;2],Vec<(&str,bool)>>::new();
    let mut boundary=BTreeSet::<[WorldKey;2]>::new();
    triangles(&mut |points,role,b|{
        b.charge(96,c)?;
        if *used>=maximum{return Err("E_LIMIT: actual radial ring topology grant".into());}
        *used+=1;
        let role=labels.get(role).copied();
        for j in 0..3{
            let a=key(points[j]);let z=key(points[(j+1)%3]);
            if a==z{return Err("E_EVIDENCE: degenerate actual ring edge".into());}
            let edge=[a.min(z),a.max(z)];
            let Some(label)=role else{
                // Retain foreign incidences too: a material alias or third
                // incident face must not masquerade as an enrolled seam.
                b.reserve(128)?;boundary.insert(edge);continue;
            };
            b.reserve(160)?;paired.entry(edge).or_default().push((label,a<z));
        }
        Ok(())
    },b)?;
    let mut graphs:[BTreeMap<WorldKey,Vec<WorldKey>>;3]=std::array::from_fn(|_|BTreeMap::new());
    for (edge,rows) in paired{
        b.charge(48,c)?;
        let [(a,direction),(z,reverse)]=rows.as_slice()else{continue;};
        let Some(&which)=requested.get(&[(*a).min(*z),(*a).max(*z)])else{continue;};
        if direction==reverse||boundary.contains(&edge){return Err("E_EVIDENCE: ring must be an opposed two-face native boundary".into());}
        b.reserve(384)?;
        graphs[which].entry(edge[0]).or_default().push(edge[1]);
        graphs[which].entry(edge[1]).or_default().push(edge[0]);
    }
    let mut used_points=BTreeSet::new();
    let mut fitted=Vec::new();
    for graph in graphs{
        let seed=*graph.keys().next().ok_or("E_EVIDENCE: independently observed ring is missing")?;
        if graph.len()<3||graph.values().any(|n|n.len()!=2||n[0]==n[1]){
            return Err("E_EVIDENCE: a real bound ring must be one closed unbranched edge cycle".into());
        }
        b.reserve(bytes(graph.len(),176)?)?;
        let mut positions=Vec::new();
        let(mut previous,mut node)=(None,seed);
        loop{
            b.charge(64,c)?;
            if !used_points.insert(node){return Err("E_BINDING: actual fit and excluded ring vertices must be disjoint".into());}
            positions.push(point(node));
            let incident=&graph[&node];
            let next=if previous==Some(incident[0]){incident[1]}else{incident[0]};
            previous=Some(node);node=next;
            if node==seed{break;}
        }
        if positions.len()!=graph.len(){return Err("E_EVIDENCE: a labeled ring contains disconnected incidence".into());}
        fitted.push(circle(&positions,tolerance,b,c)?);
    }
    let begin=fitted[0].0;let delta=sub(fitted[1].0,begin);
    let extent=length(delta);
    if !extent.is_finite()||extent<min_axis{return Err("E_EVIDENCE: two measured ring centers do not identify a usable axis".into());}
    let mut axis=scale(delta,1./extent);
    let orientation=dot(axis,gauge);
    if !orientation.is_finite()||orientation==0.{return Err("E_EVIDENCE: measured ring axis lacks its authored orientation gauge".into());}
    if orientation<0.{axis=scale(axis,-1.);}
    let exact_axis=axis.map(Range::exact);let square=sum_dot(exact_axis,exact_axis);
    for (_,normal,_,_) in &fitted{
        b.charge(96,c)?;
        let n=normal.map(Range::exact);
        let p=project(n,exact_axis,square);
        let perpendicular=(0..3).fold(Range::exact(0.),|sum,k|sum.add(p[k].square()));
        let observed=interval::sqrt_range(perpendicular.div(sum_dot(n,n)),b,c)?;
        if !observed.defined||observed.high>sine{return Err("E_EVIDENCE: actual rim normals contradict the measured component axis".into());}
    }
    let excluded=project(std::array::from_fn(|k|Range::exact(fitted[2].0[k]).sub(Range::exact(begin[k]))),exact_axis,square);
    let distance=interval::sqrt_range(excluded.into_iter().fold(Range::exact(0.),|sum,x|sum.add(x.square())),b,c)?;
    if !distance.defined||distance.high>tolerance{return Err("E_EVIDENCE: excluded measured ring does not align with the fitted axis".into());}
    Ok((begin,axis,json!({"fitCentresMetres":[fitted[0].0,fitted[1].0],"excludedCentreMetres":fitted[2].0,
        "ringRadiiMetres":fitted.iter().map(|r|r.2).collect::<Vec<_>>(),
        "maximumMeasuredRingResidualsMetres":fitted.iter().map(|r|r.3).collect::<Vec<_>>(),
        "excludedAxisResidualUpperMetres":distance.high,"source":"retained labelled native edge incidence",
        "independentOriginalCaptureQualification":false})))
}

pub(super) fn observe(interfaces:&Value,components:&[Value],maximum:usize,
    mut triangles:impl FnMut(usize,&mut TriangleSource<'_>,&mut Budget)->Result<()>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if interfaces.is_null(){return Ok(Value::Null);}
    let rows=array(interfaces)?;
    if rows.is_empty(){return Ok(Value::Null);}
    b.charge(u64::try_from(rows.len())?,c)?;
    b.reserve(bytes(rows.len(),4096)?)?;
    let mut reports=Vec::new();reports.try_reserve_exact(rows.len())?;
    let mut used=0usize;
    for row in rows{
        b.charge(96,c)?;
        let find=|key:&str,b:&mut Budget|->Result<usize>{
            let label=row[key].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact radial interface component identity")?;
            let mut selected=None;
            for (i,p) in components.iter().enumerate(){
                b.charge(4+u64::try_from(label.len())?,c)?;
                if p["id"]==label&&selected.replace(i).is_some(){
                    return Err("E_BINDING: ambiguous radial interface component".into());
                }
            }
            selected.ok_or_else(||"E_BINDING: absent radial interface component".into())
        };
        let bore=find("outerComponent",b)?;let shaft=find("innerComponent",b)?;
        if shaft==bore{return Err("E_BINDING: separately authored inner and outer radial interfaces".into());}
        let origin=vector::<3>(&row["axisOriginMetres"])?;
        let gauge=vector::<3>(&row["axisDirection"])?;
        let (origin,direction,axis_observation)=if row["axisFromSeamRings"].is_null(){
            let measured=&row["sourceDepthAxisObservation"];
            if !measured.is_null()&&(measured["schema"]!="asterion.original-depth-bearing-axis/1"||measured["heldoutUsedForAxisFit"]!=false
                ||measured["independentOriginalCaptureQualification"]!=true){return Err("E_EVIDENCE: actual admitted original-depth radial axis observation".into());}
            (origin,gauge,measured.clone())
        }else{
            let fit=b.with_live_scope(|b|rings(&row["axisFromSeamRings"],gauge,
                |visit,b|triangles(bore,visit,b),maximum,&mut used,b,c))?;
            b.reserve(crate::native_program::value_bytes(&fit.2,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            fit
        };
        let axis=direction.map(Range::exact);let exact_origin=origin.map(Range::exact);
        let axis_square=(0..3).fold(Range::exact(0.),|sum,k|sum.add(axis[k].square()));
        if !axis_square.defined||axis_square.low<=0.{return Err("E_EVIDENCE: independently nondegenerate radial interface axis".into());}
        let minimum=positive(&row["minimumRadialClearanceMetres"])?;
        let mut radial=|point:[Point;3],b:&mut Budget|->Result<[[Range;3];3]>{
            b.charge(256,c)?;
            if used>=maximum{return Err("E_LIMIT: complete radial interface triangle observation grant".into());}
            used+=1;
            let coords=point.map(|x|project(std::array::from_fn(|k|Range::exact(x[k]).sub(exact_origin[k])),axis,axis_square));
            if coords.iter().flatten().any(|v|!v.defined){return Err("E_NUMERIC: directed original radial interface positions".into());}
            Ok(coords)
        };
        let mut outer=f64::INFINITY;let mut inner=0f64;let mut counts=[0usize;2];
        triangles(bore,&mut |points,_,b|{
            let projected=radial(points,b)?;
            outer=outer.min(minimum_support(projected,axis,axis_square,b,c)?);
            counts[0]+=1;
            Ok(())
        },b)?;
        triangles(shaft,&mut |points,_,b|{
            for point in radial(points,b)?{
                let s=(0..3).fold(Range::exact(0.),|sum,k|sum.add(point[k].square()));
                let r=interval::sqrt_range(s,b,c)?;
                if !r.defined{return Err("E_NUMERIC: full inner radial interface radius".into());}
                inner=inner.max(r.high);
            }
            counts[1]+=1;
            Ok(())
        },b)?;
        let gap=Range::exact(outer).sub(Range::exact(inner));
        if counts.contains(&0)||!gap.defined||gap.low<minimum{
            return Err(format!("E_EVIDENCE: radial clearance at least {minimum} m is not established by the actual component surfaces").into());
        }
        let labels=[&row["outerComponent"],&row["innerComponent"]];
        for label in labels{b.reserve(u64::try_from(label.as_str().unwrap_or("").len())?)?;}
        reports.push(json!({"outerComponent":row["outerComponent"],"innerComponent":row["innerComponent"],"triangleCounts":counts,
            "outerRadiusLowerMetres":outer,"innerRadiusUpperMetres":inner,"radialClearanceLowerMetres":gap.low,
            "requiredMinimumMetres":minimum,"axisOriginMetres":origin,"axisDirection":direction,"axisObservation":axis_observation,"bindHinge":row["bindHinge"],"scope":"static radial separation of every triangle about the same enrolled axis"}));
    }
    Ok(json!({"schema":"asterion.native-static-radial-interface-observation/1",
        "interfaces":reports,"triangleObservations":used,"continuousArticulationVerified":false}))
}

pub(super) fn native(asset:&Value,requirements:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let p=Policy::read(policy)?;
    let components=array(&asset["components"])?;
    if asset["lengthUnit"]!="m"||components.len()>p.components{return Err("E_SCOPE: actual world-metre radial interface geometry".into());}
    observe(&requirements["radialInterfaces"],components,p.pairs,|component,consume,b|{
        let part=&components[component];
        if !part["transform"].is_null(){return Err("E_SCOPE: radial interface requires materialized world positions".into());}
        let vertices=array(&part["vertices"])?;let faces=array(&part["triangles"])?;
        if vertices.len()>p.output_vertices||faces.len()>p.faces{return Err("E_LIMIT: actual radial interface surface extent".into());}
        let labels=array(&part["faceLabels"])?;
        if labels.len()!=faces.len(){return Err("E_BINDING: actual geometric ring face role count".into());}
        for (face,label) in faces.iter().zip(labels){
            let face=array(face)?;
            if face.len()!=3{return Err("E_BINDING: complete radial interface triangle".into());}
            let ids=[count(&face[0])?,count(&face[1])?,count(&face[2])?];
            if ids.iter().any(|i|*i>=vertices.len()){return Err("E_BINDING: complete radial interface triangle".into());}
            consume([vector(&vertices[ids[0]])?,vector(&vertices[ids[1]])?,vector(&vertices[ids[2]])?],
                label.as_str().ok_or("E_BINDING: actual geometric ring face role")?,b)?;
        }
        Ok(())
    },b,c)
}

pub(super) fn reopened_hinges(radial:&Value,decoded:&Value,original_joints:&[Value],portable_tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if radial.is_null(){return Ok(Value::Null);}
    let reports=array(&radial["interfaces"])?;
    if reports.iter().all(|row|row["bindHinge"].is_null()){return Ok(Value::Null);}
    let skins=array(&decoded["skins"])?;
    if skins.len()!=1||original_joints.is_empty(){return Err("E_EXPORT: actual decoded hinge skin".into());}
    let actual_ids=array(&skins[0]["joints"])?;
    let nodes=array(&decoded["nodes"])?;
    if actual_ids.len()!=original_joints.len(){return Err("E_EXPORT: exact decoded hinge hierarchy extent".into());}
    type Matrix=[[Range;4];4];
    b.reserve(bytes(original_joints.len(),1024)?)?;
    let mut world=Vec::<Matrix>::new();
    for (i,(ordinal,joint)) in actual_ids.iter().zip(original_joints).enumerate(){
        b.charge(768,c)?;
        let node=nodes.get(count(ordinal)?).ok_or("E_EXPORT: actual reopened hinge joint node")?;
        if node["name"]!=joint["id"]||node["matrixLayout"]!="column-major"{
            return Err("E_EXPORT: exact decoded hinge joint identity and transform convention".into());
        }
        let matrix=array(&node["matrix"])?;
        if matrix.len()!=4{return Err("E_EXPORT: complete decoded hinge matrix".into());}
        let column:Vec<[Range;4]>=matrix.iter().map(|row|vector::<4>(row).map(|p|p.map(Range::exact))).collect::<Result<_>>()?;
        let local:Matrix=std::array::from_fn(|r|std::array::from_fn(|col|column[col][r]));
        let combined=if joint["parent"].is_null(){local}else{
            let parent=count(&joint["parent"])?;
            if parent>=i{return Err("E_EXPORT: topologically ordered decoded hinge ancestor".into());}
            let ancestor=world[parent];
            std::array::from_fn(|r|std::array::from_fn(|col|(0..4)
                .fold(Range::exact(0.),|value,k|value.add(ancestor[r][k].mul(local[k][col])))))
        };
        world.push(combined);
    }
    let mut accepted=Vec::new();
    for row in reports{
        let scope=&row["bindHinge"];if scope.is_null(){continue;}
        b.charge(256,c)?;b.reserve(2048)?;
        let joint=scope["joint"].as_str().ok_or("E_BINDING: signed decoded hinge identity")?;
        let index=original_joints.iter().position(|v|v["id"]==joint).ok_or("E_EXPORT: signed hinge omitted by decoded hierarchy")?;
        let axis_index=match scope["localAxis"].as_str(){Some("x")=>0,Some("y")=>1,Some("z")=>2,
            _=>return Err("E_BINDING: actual decoded hinge local axis".into())};
        let axis=vector::<3>(&row["axisDirection"])?.map(Range::exact);
        let source_origin=vector::<3>(&row["axisOriginMetres"])?.map(Range::exact);
        let matrix=world[index];
        let axis_square=sum_dot(axis,axis);
        let offset=std::array::from_fn(|i|matrix[i][3].sub(source_origin[i]));
        let delta=project(offset,axis,axis_square);
        let local=std::array::from_fn(|i|matrix[i][axis_index]);
        let direction=project(local,axis,axis_square);
        let off=interval::sqrt_range(delta.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square())),b,c)?;
        let sin2=direction.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square())).div(sum_dot(local,local));
        let tilt=interval::sqrt_range(sin2,b,c)?;
        let projection=sum_dot(local,axis);
        let pivot_tolerance=scope.get("maximumReopenedPivotDistanceMetres").map(positive).transpose()?.unwrap_or(portable_tolerance);
        let angle_tolerance=scope.get("maximumReopenedAxisSine").map(positive).transpose()?.unwrap_or(portable_tolerance);
        if angle_tolerance>=1.||!projection.defined||projection.low<=0.||!off.defined||!tilt.defined||
            off.high>pivot_tolerance||tilt.high>angle_tolerance{
            return Err("E_EXPORT: reopened joint frame does not bind to its independently reopened measured rim axis".into());
        }
        accepted.push(json!({"joint":joint,"measuredPivotAxisDistanceUpperMetres":off.high,
            "measuredAxisAngleSineUpper":tilt.high,"sameOrientation":true,"decodedWorldHierarchyUsed":true}));
    }
    Ok(json!({"schema":"asterion.reopened-radial-hinges/1","hinges":accepted,"dynamicEnvelopeQualified":false}))
}

#[cfg(test)]
mod future_radial_interface_fixtures{
    use super::*;
    #[test]
    fn observed_axis_comes_from_two_rims_and_must_match_an_excluded_rim(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let scope=json!({"rings":[{"firstFaceLabel":"f0","secondFaceLabel":"z0"},
            {"firstFaceLabel":"f1","secondFaceLabel":"z1"},{"firstFaceLabel":"f2","secondFaceLabel":"z2"}],
            "maximumRingResidualMetres":1e-7,"minimumCentreSeparationMetres":0.1,"maximumAxisNormalSine":1e-5});
        let read=|offset:f64,b:&mut Budget|{
            let mut used=0;
            rings(&scope,[0.,0.,1.],|visit,b|{
                for (i,z) in [0.,0.24,0.12].into_iter().enumerate(){
                    let x=0.001+if i==2{offset}else{0.};let y= -0.002;
                    let p=[[x+0.02,y,z],[x,y+0.02,z],[x-0.02,y,z],[x,y-0.02,z]];
                    for j in 0..4{
                        let next=(j+1)%4;
                        visit([p[j],p[next],[x,y,z+0.01]],&format!("f{i}"),b)?;
                        visit([p[next],p[j],[x,y,z-0.01]],&format!("z{i}"),b)?;
                    }
                }
                Ok(())
            },96,&mut used,b,&c)
        };
        let (origin,dir,observation)=read(0.,&mut b).unwrap();
        assert!(length(sub(origin,[0.001,-0.002,0.]))<1e-12);
        assert!(length(sub(dir,[0.,0.,1.]))<1e-12);
        assert_eq!(observation["fitCentresMetres"].as_array().unwrap().len(),2);
        assert!(read(0.005,&mut b).unwrap_err().to_string().contains("excluded measured ring"));
    }

    #[test]
    fn actual_bore_mid_edge_clearance_is_not_the_corner_radius(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let scope=json!([{"outerComponent":"bore","innerComponent":"pin","axisOriginMetres":[0.,0.,0.],
            "axisDirection":[0.,0.,2.],"minimumRadialClearanceMetres":0.003}]);
        let parts=[json!({"id":"bore"}),json!({"id":"pin"})];
        let observe_at=|bore:f64,b:&mut Budget|observe(&scope,&parts,2,
            |i,visit,b|if i==0{visit([[bore,-0.01,0.],[bore,0.01,0.],[bore,0.01,0.24]],"fixture",b)}
            else{visit([[0.01,0.,0.],[0.006,0.006,0.],[0.01,0.,0.24]],"fixture",b)},b,&c);
        let accepted=observe_at(0.014,&mut b).unwrap();
        let lower=number(&accepted["interfaces"][0]["radialClearanceLowerMetres"]).unwrap();
        assert!((0.0039..=0.004001).contains(&lower));
        let bad=observe_at(0.012,&mut b).unwrap_err();
        assert!(bad.to_string().contains("radial clearance"));
        let false_positive=observe(&scope,&parts,2,|i,visit,b|if i==0{
            // The projected triangle contains the signed axis, despite all
            // three corners being outside the pin.
            visit([[0.02,0.02,0.],[-0.02,0.02,0.],[0.,-0.02,0.24]],"fixture",b)
        }else{visit([[0.01,0.,0.],[0.006,0.006,0.],[0.01,0.,0.24]],"fixture",b)},&mut b,&c);
        assert!(false_positive.unwrap_err().to_string().contains("radial clearance"));
    }
}

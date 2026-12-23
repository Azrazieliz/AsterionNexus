//! Independently loaded original edge or face corners on a finite support
//! sheet. Their verified convex hull is the complete contact locus. The
//! corner resultants do not identify a distributed pressure law.
use super::{BoundaryLaw,Budget,Path,Point,Range,Result,Segment,TimedLaw,Triangle,Value,bytes,
    contact_gap,correlated_narrow,cross,dot,interval,json,real,size,vertex_face_anchors};
use std::sync::atomic::AtomicBool;

pub(in crate::owned_mechanics) const FINITE_COUPLED_EDGE_NORMAL_KIND:&str="exact-two-lane-original-edge-normal-resultant";
pub(in crate::owned_mechanics) const FINITE_COUPLED_EDGE_COULOMB_KIND:&str="exact-two-lane-original-edge-coulomb-resultant";
pub(in crate::owned_mechanics) const FINITE_COUPLED_FACE_NORMAL_KIND:&str="exact-three-lane-original-face-normal-resultant";
pub(in crate::owned_mechanics) const FINITE_COUPLED_FACE_COULOMB_KIND:&str="exact-three-lane-original-face-coulomb-resultant";
const EDGE_SCOPE:&str="two distinct original corner resultants; intermediate geometric edge contact does not identify a pressure distribution";
const FACE_SCOPE:&str="three distinct original corner resultants on a certified positive finite face; no identified pressure distribution";

pub(in crate::owned_mechanics) fn coupled_kind(kind:&str)->Option<(usize,bool)>{
    match kind{
        FINITE_COUPLED_EDGE_NORMAL_KIND=>Some((2,false)),
        FINITE_COUPLED_EDGE_COULOMB_KIND=>Some((2,true)),
        FINITE_COUPLED_FACE_NORMAL_KIND=>Some((3,false)),
        FINITE_COUPLED_FACE_COULOMB_KIND=>Some((3,true)),
        _=>None,
    }
}
enum Features<'a>{Edge([(&'a str,usize);2]),Face([(&'a str,usize);3])}
impl<'a> Features<'a>{
    fn lanes(&self)->&[(&'a str,usize)]{match self{Self::Edge(rows)=>rows,Self::Face(rows)=>rows}}
}

pub(super) struct Bearing<'a>{
    chart:super::super::cartesian_face_slide::Chart,
    side:usize,
    coulomb:bool,
    features:Features<'a>,
}
pub(super) fn admitted<'a>(program:&Value,laws:&[TimedLaw<'a>])->Option<Bearing<'a>>{
    if program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]!=true{return None;}
    let read=|row:&TimedLaw<'a>|->Option<(BoundaryLaw<'a>,super::super::cartesian_face_slide::Chart,usize,usize)>{
        let law=row.law;
        if row.range!=[0.,1.]||law.transition_endpoint.is_some()||
            law.impact_rotation_chart.is_some()||law.rotating_deforming_bearing.is_some()||law.moving_edge_event.is_some(){
            return None;
        }
        let chart=law.moving_cartesian_face?;
        if chart.material_carrier(){return None;}
        let (side,corner,_)=vertex_face_anchors(law)?;
        (law.ordered_second_face==Some(1-side)).then_some((law,chart,side,corner))
    };
    let (a,chart,side,p)=read(laws.first()?)?;
    let read_other=|entry:&TimedLaw<'a>|->Option<(&'a str,usize)>{
        let (z,other,z_side,q)=read(entry)?;
        (a.id!=z.id&&p!=q&&side==z_side&&chart.axis==other.axis&&chart.sign==other.sign&&chart.direction==other.direction&&
            a.frictionless_finite_patch==z.frictionless_finite_patch).then_some((z.id,q))
    };
    let coulomb=!a.frictionless_finite_patch;
    let features=match laws{
        [_,second] if program["collision"]["allowSignedSimultaneousFiniteEdgeSeats"]==true&&
            (!coulomb||program["collision"]["allowSignedSimultaneousFiniteEdgeTraction"]==true)=>{
                let mut lanes=[(a.id,p),read_other(second)?];
                lanes.sort_unstable_by_key(|lane|lane.1);Features::Edge(lanes)
            }
        [_,second,third] if program["collision"]["allowSignedSimultaneousFiniteFaceSeats"]==true&&
            (!coulomb||program["collision"]["allowSignedSimultaneousFiniteFaceTraction"]==true)=>{
                let z=read_other(second)?;let w=read_other(third)?;
                if z.0==w.0||z.1==w.1{return None;}
                let mut lanes=[(a.id,p),z,w];lanes.sort_unstable_by_key(|lane|lane.1);Features::Face(lanes)
            }
        _=>return None,
    };
    Some(Bearing{chart,side,coulomb,features})
}

struct Seat{weights:[Range;3],gradient:Vec<Range>}
enum Locus{Edge{remaining:usize,clear:Range,length:Range},Face{area:Range}}
struct Minor{coordinates:[usize;3],value:Range}
struct Proof{rows:Vec<Seat>,locus:Locus,minor:Minor}
fn excludes_zero(value:Range)->bool{value.defined&&(value.low>0.||value.high<0.)}
fn determinant(rows:&[[Range;3]])->Range{
    let [a,z]=[rows[0],rows[1]];
    if rows.len()==2{return a[0].mul(z[1]).sub(a[1].mul(z[0]));}
    let q=rows[2];
    a[0].mul(z[1].mul(q[2]).sub(z[2].mul(q[1])))
        .sub(a[1].mul(z[0].mul(q[2]).sub(z[2].mul(q[0]))))
        .add(a[2].mul(z[0].mul(q[1]).sub(z[1].mul(q[0]))))
}
fn independent_minor(rows:&[Seat],b:&mut Budget,c:&AtomicBool)->Result<Option<Minor>>{
    let n=rows[0].gradient.len();
    if rows.iter().any(|row|row.gradient.len()!=n){return Err("E_INVARIANT: original coupled support covector extent".into());}
    for i in 0..n{
        for j in i+1..n{
            b.charge(32,c)?;
            if rows.len()==2{
                let values=[0,1].map(|r|[rows[r].gradient[i],rows[r].gradient[j],Range::exact(0.)]);
                let value=determinant(&values);
                if excludes_zero(value){return Ok(Some(Minor{coordinates:[i,j,0],value}));}
            }else{
                for k in j+1..n{
                    b.charge(72,c)?;
                    let coordinates=[i,j,k];
                    let values=[0,1,2].map(|row|coordinates.map(|index|rows[row].gradient[index]));
                    let value=determinant(&values);
                    if excludes_zero(value){return Ok(Some(Minor{coordinates,value}));}
                }
            }
        }
    }
    Ok(None)
}
fn observe_cell(model:&correlated_narrow::Source<'_>,state:&interval::State<'_>,bearing:&Bearing<'_>,coordinates:usize,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Proof>>{
    let Some(cell)=model.enclose(state,program,b,c)?else{return Ok(None);};
    let side=bearing.side;let chart=bearing.chart;
    let body=3*side;
    let support=3*(1-side);
    let direction:Point=chart.direction().map(Range::exact);
    let norm=interval::sqrt_range(dot(direction,direction),b,c)?;
    if !norm.defined||norm.low<=0.{return Ok(None);}
    let locus=match &bearing.features{
        Features::Edge(lanes)=>{
            let [p,q]=lanes.map(|lane|lane.1);
            let remaining=3-p-q; // corner identities 0+1+2=3
            let clear=dot(direction,cell.coupled_corner_difference(support,body+remaining)).div(norm);
            let vector=cell.coupled_corner_difference(body+q,body+p);
            let length=interval::sqrt_range(vector.into_iter().fold(Range::exact(0.),|sum,x|sum.add(x.square())),b,c)?;
            if !clear.defined||clear.low<=0.||!length.defined||length.low<=0.{return Ok(None);}
            Locus::Edge{remaining,clear,length}
        }
        Features::Face(_)=>{
            let x=cell.coupled_corner_difference(body,body+1);let z=cell.coupled_corner_difference(body,body+2);
            // All corners separately close the same signed support normal.
            // Opposing orientation and exact local convex incidence make
            // this the actual positive area, not a projected overlap guess.
            let area=dot(direction,cross(x,z)).div(norm).mul(Range::exact(-0.5));
            if !area.defined||area.low<=0.{return Ok(None);}
            Locus::Face{area}
        }
    };
    let mut rows=Vec::new();let lanes=bearing.features.lanes();
    b.reserve(bytes(lanes.len(),std::mem::size_of::<Seat>())?)?;rows.try_reserve_exact(lanes.len())?;
    for &(_,v) in lanes{
        let Some(weights)=cell.sliding_fixed_normal_barycentric(side,v,chart.axis,chart.sign,b,c)?else{return Ok(None);};
        let Some(gradient)=model.fixed_normal_focal(side,v,chart,coordinates,state,None,program,b,c)?else{return Ok(None);};
        rows.push(Seat{weights,gradient});
    }
    let Some(minor)=independent_minor(&rows,b,c)?else{return Ok(None);};
    Ok(Some(Proof{rows,locus,minor}))
}
fn bounds(value:Range)->[f64;2]{[value.low,value.high]}
fn witness(proof:Proof,bearing:&Bearing<'_>,ordered:[usize;2],window:[f64;2],depth:usize,
    b:&mut Budget)->Result<Value>{
    b.reserve(bytes(proof.rows[0].gradient.len(),512)?.checked_add(12288).ok_or("E_LIMIT: actual coupled contact certificate")?)?;
    let [body,support]=[ordered[bearing.side],ordered[1-bearing.side]];
    let source=bearing.features.lanes();
    let (kind,classification,key)=match (&proof.locus,bearing.coulomb){
        (Locus::Edge{..},coulomb)=>(if coulomb{FINITE_COUPLED_EDGE_COULOMB_KIND}else{FINITE_COUPLED_EDGE_NORMAL_KIND},
            "proved-exact-two-lane-original-edge-bearing","exactCoupledFiniteEdgeSupport"),
        (Locus::Face{..},coulomb)=>(if coulomb{FINITE_COUPLED_FACE_COULOMB_KIND}else{FINITE_COUPLED_FACE_NORMAL_KIND},
            "proved-exact-three-lane-original-face-bearing","exactCoupledFiniteFaceSupport"),
    };
    let lanes=proof.rows.into_iter().zip(source).map(|(row,&(id,corner))|json!({
        "kind":kind,"constraint":id,"actualTriangles":ordered,"parameter":window,
        "vertexTriangle":body,"faceTriangle":support,"vertexCorner":corner,
        "actualSourceClockFocalCoincidence":true,
        "actualSlidingFaceMaterialWeights":row.weights.map(bounds),
        "actualFixedWorldNormalDirection":bearing.chart.direction(),
        "lawUsesExplicitWorldNormalDirection":bearing.chart.direction.is_some(),
        "focalNormalGradientBounds":row.gradient.into_iter().map(bounds).collect::<Vec<_>>(),
        "forceNotYetProved":true
    })).collect::<Vec<_>>();
    let (remaining,clear,length,area)=match proof.locus{
        Locus::Edge{remaining,clear,length}=>(Some(remaining),Some(bounds(clear)),Some(bounds(length)),None),
        Locus::Face{area}=>(None,None,None,Some(bounds(area))),
    };
    let mut cell=json!({"parameter":window,"depth":depth,"classification":classification});
    cell[key]=json!({"actualTriangles":ordered,"bodyTriangle":body,"supportTriangle":support,
        "originalCornerOrder":source.iter().map(|lane|lane.1).collect::<Vec<_>>(),"unsupportedCorner":remaining,
        "remainingCornerPositiveNormalClearanceMetres":clear,"contactEdgeLengthMetres":length,
        "certifiedGeometricContactAreaSquareMetres":area,"independentNormalWorkMinor":{
            "coordinates":&proof.minor.coordinates[..source.len()],"determinant":bounds(proof.minor.value)},
        "scope":if source.len()==2{EDGE_SCOPE}else{FACE_SCOPE},"pressureDistributionIdentified":false,
        "requiresCommonCoulombMaterialAndSlipReopening":bearing.coulomb,"lanes":lanes
    });
    Ok(cell)
}

pub(super) fn observe(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,
    program:&Value,policy:&Value,bearing:Bearing<'_>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;
    let width=real(&policy["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.{return Err("E_TYPE: actual coupled finite edge proof partition".into());}
    if triangles[first].radius!=0.||triangles[second].radius!=0.||contact_gap(policy)?.is_some(){
        return Err("E_SCOPE: coupled edge lane proof admits actual zero-thickness finite source surfaces without a proximity substitute".into());
    }
    let coords=path.previous.len();
    let limit=size(&program["continuous"]["forceBalance"]["maximumCoordinates"])?;
    if coords<bearing.features.lanes().len()||coords>limit{return Err("E_SCOPE: actual separate finite work coordinates outside their manifold grant".into());}
    let mut positions=[[&Value::Null;3];6];
    for (row,vertex) in positions.iter_mut().zip(triangles[first].vertices.into_iter().chain(triangles[second].vertices)){
        let p=sources[vertex]["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original finite edge and support corners")?;
        *row=[&p[0],&p[1],&p[2]];
    }
    let model=correlated_narrow::Source::read_bound_positions(positions,size(&program["maximumExpressionDepth"])?,b,c)?;
    let capacity=maximum.checked_add(depth).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: coupled edge interval capacity")?;
    b.reserve(bytes(capacity,std::mem::size_of::<Value>())?
        .checked_add(bytes(depth+1,std::mem::size_of::<Segment>())?).ok_or("E_LIMIT: actual coupled edge partition")?)?;
    let mut pending=Vec::new();pending.try_reserve_exact(depth+1)?;
    let mut cells=Vec::new();cells.try_reserve_exact(capacity)?;
    pending.push(Segment{low:0.,high:1.,depth:0});
    let mut tested=0usize;let mut all_proved=true;let mut cursor=0.;
    while let Some(cell)=pending.pop(){
        b.charge(24,c)?;
        let proof=if tested<maximum{
            tested+=1;
            b.with_live_scope(|b|{
                let Some(model)=&model else{return Ok(None);};
                let u=Range::interval(cell.low,cell.high);
                let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                for position in positions{
                    for term in position{if !interval::evaluate(term,&state,program,b,c)?.defined{return Ok(None);}}
                }
                observe_cell(model,&state,&bearing,coords,program,b,c)?
                    .map(|proof|witness(proof,&bearing,[first,second],[cell.low,cell.high],cell.depth,b)).transpose()
            })?
        }else{None};
        if proof.is_none()&&tested<maximum&&cell.depth<depth&&(cell.high-cell.low)>width{
            let mid=cell.low+(cell.high-cell.low)*0.5;
            if cell.low<mid&&mid<cell.high{
                pending.push(Segment{low:mid,high:cell.high,depth:cell.depth+1});
                pending.push(Segment{low:cell.low,high:mid,depth:cell.depth+1});
                continue;
            }
        }
        if cell.low!=cursor||cell.low>=cell.high{return Err("E_INVARIANT: actual coupled edge proof coverage gap".into());}
        cursor=cell.high;
        if let Some(value)=proof{let retained=super::super::held(&value,b,c)?;b.reserve(retained)?;cells.push(value);}
        else{
            b.reserve(1024)?;all_proved=false;
            cells.push(json!({"parameter":[cell.low,cell.high],"depth":cell.depth,"classification":"unresolved-actual-coupled-finite-edge-seat"}));
        }
    }
    if cursor!=1.{return Err("E_INVARIANT: actual coupled edge proof lacks full clock coverage".into());}
    b.reserve(2048)?;
    Ok(json!({"triangles":[first,second],"intervals":cells,"coverageComplete":true,
        "parameter":[0.,1.],"testedTemporalCells":tested,"state":if all_proved{"proved"}else{"unresolved"}}))
}

fn read_range(value:&Value)->Result<Range>{
    let row=value.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual coupled edge directed bounds")?;
    Ok(Range::interval(real(&row[0])?,real(&row[1])?))
}
pub(in crate::owned_mechanics) fn coupled_lanes<'a>(cell:&'a Value,pair:&Value,b:&mut Budget,c:&AtomicBool)->Result<&'a[Value]>{
    let edge=&cell["exactCoupledFiniteEdgeSupport"];let face=&cell["exactCoupledFiniteFaceSupport"];
    let (patch,count,classification)=if !edge.is_null()&&face.is_null(){
        (edge,2,"proved-exact-two-lane-original-edge-bearing")
    }else if edge.is_null()&&!face.is_null(){
        (face,3,"proved-exact-three-lane-original-face-bearing")
    }else if edge.is_null()&&face.is_null(){
        return Ok(&[]);
    }else{return Err("E_INVARIANT: one actual coupled finite feature locus per collision cell".into());};
    b.charge(144,c)?;
    if cell["classification"]!=classification||!cell["exactFiniteLoadSupport"].is_null()||
        patch["actualTriangles"]!=pair["triangles"]||patch["scope"]!=(if count==2{EDGE_SCOPE}else{FACE_SCOPE})||patch["pressureDistributionIdentified"]!=false{
        return Err("E_INVARIANT: actual coupled contact provenance and independent collision cell".into());
    }
    let coulomb=patch["requiresCommonCoulombMaterialAndSlipReopening"].as_bool().ok_or("E_INVARIANT: actual coupled finite material law kind")?;
    let body=&patch["bodyTriangle"];let support=&patch["supportTriangle"];
    if body==support||[body,support].into_iter().any(|v|v!=&pair["triangles"][0]&&v!=&pair["triangles"][1]){
        return Err("E_INVARIANT: actual paired finite body and support for each seat".into());
    }
    let lanes=patch["lanes"].as_array().filter(|v|v.len()==count).ok_or("E_INVARIANT: all actual distinct source seats")?;
    let corners=patch["originalCornerOrder"].as_array().filter(|v|v.len()==count).ok_or("E_INVARIANT: actual finite contact original corners")?;
    let [p,q]=[size(&corners[0])?,size(&corners[1])?];
    if count==2{
        let r=size(&patch["unsupportedCorner"])?;
        let edge=read_range(&patch["contactEdgeLengthMetres"])?;
        let gap=read_range(&patch["remainingCornerPositiveNormalClearanceMetres"])?;
        if !(p<q&&q<3&&r<3&&r!=p&&r!=q&&edge.defined&&edge.low>0.&&gap.defined&&gap.low>0.)||
            !patch["certifiedGeometricContactAreaSquareMetres"].is_null(){
            return Err("E_INVARIANT: exact edge incidence cannot duplicate a physical load feature".into());
        }
    }else{
        let area=read_range(&patch["certifiedGeometricContactAreaSquareMetres"])?;
        if [p,q,size(&corners[2])?]!=[0,1,2]||!area.defined||area.low<=0.||
            !patch["unsupportedCorner"].is_null()||!patch["remainingCornerPositiveNormalClearanceMetres"].is_null()||
            !patch["contactEdgeLengthMetres"].is_null(){
            return Err("E_INVARIANT: actual complete positive face contact area and distinct original corners".into());
        }
    }
    let minor=&patch["independentNormalWorkMinor"];
    let chosen=minor["coordinates"].as_array().filter(|v|v.len()==count).ok_or("E_INVARIANT: actual coupled local work minor")?;
    let mut indices=[0usize;3];
    for (out,value) in indices.iter_mut().zip(chosen){*out=size(value)?;}
    if indices[..count].windows(2).any(|p|p[0]>=p[1]){return Err("E_INVARIANT: actual independent work columns".into());}
    let mut columns=[[Range::exact(0.);3];3];
    let mut direction=None;let mut explicit=None;let mut n=None;
    for (k,lane) in lanes.iter().enumerate(){
        let gradient=lane["focalNormalGradientBounds"].as_array().filter(|v|indices[count-1]<v.len()).ok_or("E_INVARIANT: actual source work covectors")?;
        if n.replace(gradient.len()).is_some_and(|prior|prior!=gradient.len())||
            lane["vertexCorner"]!=corners[k]||lane["kind"].as_str().and_then(coupled_kind)!=Some((count,coulomb))||
            &lane["vertexTriangle"]!=body||&lane["faceTriangle"]!=support||lane["actualTriangles"]!=pair["triangles"]||
            lane["parameter"]!=cell["parameter"]||lane["actualSourceClockFocalCoincidence"]!=true||lane["forceNotYetProved"]!=true||
            lane["constraint"].as_str().is_none_or(str::is_empty)||lanes[..k].iter().any(|old|old["constraint"]==lane["constraint"]){
            return Err("E_INVARIANT: actual coupled support row does not match signed original feature".into());
        }
        let world=lane["actualFixedWorldNormalDirection"].as_array().filter(|v|v.len()==3).ok_or("E_INVARIANT: exact shared finite support direction")?;
        let current=[real(&world[0])?,real(&world[1])?,real(&world[2])?];
        let mode=lane["lawUsesExplicitWorldNormalDirection"].as_bool().ok_or("E_INVARIANT: actual exact support normal law chart")?;
        if current==[0.;3]||direction.replace(current).is_some_and(|value|value!=current)||
            explicit.replace(mode).is_some_and(|value|value!=mode){
            return Err("E_INVARIANT: genuine coupled normal lanes require the same nonzero original support orientation".into());
        }
        let weights=lane["actualSlidingFaceMaterialWeights"].as_array().filter(|v|v.len()==3).ok_or("E_INVARIANT: finite corner directed face material weights")?;
        for weight in weights{
            let w=read_range(weight)?;
            if !w.defined||w.low<=0.||w.high>=1.{return Err("E_INVARIANT: actual corner outside finite support".into());}
        }
        for (out,&i) in columns[k][..count].iter_mut().zip(&indices[..count]){*out=read_range(&gradient[i])?;}
    }
    let det=determinant(&columns[..count]);
    let claimed=read_range(&minor["determinant"])?;
    if !excludes_zero(det)||!claimed.defined||det.low!=claimed.low||det.high!=claimed.high{
        return Err("E_INVARIANT: exact independently readable coupled normal work rank".into());
    }
    Ok(lanes)
}
pub(in crate::owned_mechanics) fn coupled_seat_matches_cell(seat:&Value,cell:&Value,pair:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    Ok(coupled_lanes(cell,pair,b,c)?.iter().any(|member|std::ptr::eq(seat,member)))
}

/// Separate exact-clock terminal law. The measured normal rows are not
/// sustained load windows, and no pressure concentration is inferred
/// from the rest of the geometric edge/face contact locus.
pub(super) fn admitted_terminal<'a>(program:&Value,laws:&[TimedLaw<'a>])->Result<Option<Bearing<'a>>>{
    if program["collision"]["allowMeasuredSimultaneousTerminalMaterialPoints"]!=true||
        program["frictionSolve"]["allowMeasuredTerminalMaterialFriction"]!=true||
        !program["continuous"]["forceBalance"].is_null()||!matches!(laws.len(),2|3)||
        laws.iter().any(|entry|!entry.law.measured_terminal_material||entry.range!=[0.,1.]||
            entry.law.transition_endpoint.is_some()||entry.law.impact_rotation_chart.is_some()||entry.law.moving_edge_event.is_some()){
        return Ok(None);
    }
    let head=laws[0].law;
    let Some((side,corner,_))=vertex_face_anchors(head)else{return Ok(None);};
    let read=|row:&TimedLaw<'a>|->Option<(&'a str,usize)>{
        let (body,next,_)=vertex_face_anchors(row.law)?;
        (body==side&&row.law.ordered_second_face==Some(1-side)&&next!=corner&&row.law.id!=head.id)
            .then_some((row.law.id,next))
    };
    if head.ordered_second_face!=Some(1-side){return Ok(None);}
    let Some(second)=read(&laws[1])else{return Ok(None);};
    let features=if laws.len()==3{
        let Some(third)=read(&laws[2])else{return Ok(None);};
        if third.0==second.0||third.1==second.1{return Ok(None);}
        let mut lanes=[(head.id,corner),second,third];lanes.sort_unstable_by_key(|lane|lane.1);Features::Face(lanes)
    }else{
        let mut lanes=[(head.id,corner),second];lanes.sort_unstable_by_key(|lane|lane.1);Features::Edge(lanes)
    };
    let map=program["collision"]["measuredTerminalSupportDirections"].as_object()
        .ok_or("E_SCOPE: signed independent metric directions for the measured terminal load points")?;
    let read_direction=|id:&str|->Result<[f64;3]>{
        let row=map.get(id).and_then(Value::as_array).filter(|v|v.len()==3)
            .ok_or("E_SCOPE: actual declared terminal point direction is absent")?;
        Ok([real(&row[0])?,real(&row[1])?,real(&row[2])?])
    };
    let direction=read_direction(head.id)?;
    for (id,_) in features.lanes(){if read_direction(id)?!=direction{return Ok(None);}}
    let chart=super::super::cartesian_face_slide::Chart::verified_fixed_direction(direction)?;
    Ok(Some(Bearing{chart,side,coulomb:true,features}))
}

#[allow(clippy::too_many_arguments)]
fn terminal_path(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,
    program:&Value,policy:&Value,bearing:&Bearing<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if triangles[first].radius!=0.||triangles[second].radius!=0.||contact_gap(policy)?.is_some()||
        path.previous.len()<bearing.features.lanes().len(){return Ok(None);}
    let chart=bearing.chart;
    let direction=chart.direction();
    let normal=direction.map(Range::exact);
    let length=interval::sqrt_range(dot(normal,normal),b,c)?;
    if !length.defined||length.low<=0.{return Ok(None);}
    let mut positions=[[&Value::Null;3];6];
    for (row,vertex) in positions.iter_mut().zip(triangles[first].vertices.into_iter().chain(triangles[second].vertices)){
        let p=sources[vertex]["position"].as_array().filter(|v|v.len()==3)
            .ok_or("E_BINDING: original simultaneous terminal material surface corner")?;
        *row=[&p[0],&p[1],&p[2]];
    }
    let Some(model)=correlated_narrow::Source::read_bound_positions(positions,size(&program["maximumExpressionDepth"])?,b,c)?
        else{return Ok(None);};
    let locals=3*bearing.side;let support=3*(1-bearing.side);
    let support_terms=[positions[support],positions[support+1],positions[support+2]];
    let mut phase_controls=[[Range::exact(0.);4];3];
    let count=if path.cubic{4}else{2};
    let h=Range::exact(path.dt).div(Range::exact(3.));
    for (corner,controls) in phase_controls.iter_mut().enumerate(){
        let found=b.with_live_scope(|b|{
            let Some(gap)=super::prepare_fixed_normal_gap(positions[locals+corner],support_terms,direction,program,b,c)?
                else{return Ok(None);};
            let Some([at_start,v0])=gap.affine_endpoint(path.previous,path.previous_velocity,time,b,c)?else{return Ok(None);};
            let Some([at_end,v1])=gap.affine_endpoint(path.current,path.current_velocity,time+path.dt,b,c)?else{return Ok(None);};
            let points=if path.cubic{[at_start,at_start.add(h.mul(v0)),at_end.sub(h.mul(v1)),at_end]}
                else{[at_start,at_end,Range::exact(0.),Range::exact(0.)]};
            Ok(Some(points.map(|v|v.div(length))))
        })?;
        let Some(found)=found else{return Ok(None);};*controls=found;
        let seated=bearing.features.lanes().iter().any(|lane|lane.1==corner);
        let edge=controls[count-1];
        // Positive first basis and nonnegative remaining coefficients
        // certify strict clearance for every open incoming phase time.
        if controls[0].low<=0.||controls[..count].iter().any(|v|!v.defined||v.low<0.)||
            (if seated{edge.low!=0.||edge.high!=0.}else{edge.low<=0.}){return Ok(None);}
    }
    let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;
    let min_width=real(&policy["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||min_width<=0.||min_width>1.{
        return Err("E_TYPE: actual simultaneous terminal support interval grant".into());
    }
    b.reserve(bytes(depth+1,std::mem::size_of::<Segment>())?.checked_add(bytes(maximum,256)?).ok_or("E_LIMIT: actual terminal proof cells")?)?;
    let mut pending=Vec::new();pending.try_reserve_exact(depth+1)?;
    let mut observed=Vec::new();observed.try_reserve_exact(maximum)?;
    let mut count_tested=0usize;let mut coverage=0.;
    pending.push(Segment{low:0.,high:1.,depth:0});
    while let Some(cell)=pending.pop(){
        b.charge(32,c)?;
        if count_tested==maximum{return Ok(None);}count_tested+=1;
        let q=Range::interval(cell.low,cell.high);
        let coordinate=|i|path.value(i,q,false);let velocity=|i|path.value(i,q,true);
        let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(q.mul(Range::exact(path.dt))))};
        let admitted=b.with_live_scope(|b|{
            for p in positions{for term in p{if !interval::evaluate(term,&state,program,b,c)?.defined{return Ok(false);}}}
            let Some(current)=model.enclose(&state,program,b,c)?else{return Ok(false);};
            current.fixed_face_orientation_positive(bearing.side,chart.axis,chart.sign,b,c)
        })?;
        if admitted{
            if coverage!=cell.low||cell.high<=cell.low{return Err("E_INVARIANT: actual simultaneous terminal support partition".into());}
            coverage=cell.high;observed.push([cell.low,cell.high]);
        }else{
            let m=cell.low+(cell.high-cell.low)*0.5;
            if cell.depth>=depth||cell.high-cell.low<=min_width||m<=cell.low||m>=cell.high{return Ok(None);}
            pending.push(Segment{low:m,high:cell.high,depth:cell.depth+1});
            pending.push(Segment{low:cell.low,high:m,depth:cell.depth+1});
        }
    }
    if coverage!=1.{return Ok(None);}
    let coordinate=|i|path.current.get(i).copied().map(Range::exact).ok_or_else(||"E_BINDING: original terminal point coordinate".into());
    let velocity=|i|path.current_velocity.get(i).copied().map(Range::exact).ok_or_else(||"E_BINDING: original terminal point velocity".into());
    let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time+path.dt))};
    let Some(terminal)=observe_cell(&model,&state,bearing,path.current.len(),program,b,c)?else{return Ok(None);};
    let lanes=bearing.features.lanes();
    let ordered=[first,second];let body=ordered[bearing.side];let support=ordered[1-bearing.side];
    let extent=bytes(path.current.len(),512)?.checked_add(12288).ok_or("E_LIMIT: actual simultaneous terminal geometry witness")?;
    b.reserve(extent)?;
    let points=terminal.rows.into_iter().zip(lanes).map(|(row,&(id,corner))|json!({
        "constraint":id,"originalBodyCorner":corner,"actualTerminalMaterialWeights":row.weights.map(bounds),
        "actualNormalGradientBounds":row.gradient.into_iter().map(bounds).collect::<Vec<_>>(),
        "onlyAtTerminalClock":true
    })).collect::<Vec<_>>();
    let locus=match terminal.locus{
        Locus::Edge{remaining,clear,length}=>json!({"kind":"complete-finite-edge","originalOpenCorner":remaining,
            "nonseatedCornerGapMetres":bounds(clear),"lengthMetres":bounds(length)}),
        Locus::Face{area}=>json!({"kind":"complete-finite-face","areaSquareMetres":bounds(area)}),
    };
    Ok(Some(json!({"triangles":ordered,"state":"proved","coverageComplete":true,"parameter":[0.,1.],
        "testedTemporalCells":count_tested,"intervals":[{"parameter":[0.,1.],"depth":0,
            "classification":"proved-open-incoming-flight-with-simultaneous-measured-terminal-points",
            "exactMeasuredTerminalMaterialPoints":{
                "actualTriangles":ordered,"bodyTriangle":body,"supportTriangle":support,
                "supportDirection":direction,"strictOpenPhaseClearanceForAllOriginalCorners":true,
                "signedMetreGapBernsteinControls":phase_controls.map(|row|row[..count].iter().copied().map(bounds).collect::<Vec<_>>()),
                "supportOrientationClockCells":observed,"terminalLocus":locus,
                "independentNormalWorkMinor":{"coordinates":&terminal.minor.coordinates[..lanes.len()],
                    "determinant":bounds(terminal.minor.value)},
                "lanes":points,"pressureDistributionIdentified":false,"noContinuousFrictionForceClaim":true
            }}]})))
}
#[allow(clippy::too_many_arguments)]
pub(super) fn observe_terminal(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,
    program:&Value,policy:&Value,bearing:Bearing<'_>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|terminal_path(first,second,triangles,sources,path,time,program,policy,&bearing,b,c))?;
    if let Some(value)=out{
        let retained=super::super::held(&value,b,c)?;b.reserve(retained)?;return Ok(value);
    }
    b.reserve(2048)?;
    Ok(json!({"triangles":[first,second],"intervals":[{"parameter":[0.,1.],
        "classification":"unresolved-actual-simultaneous-terminal-material-points"}],"coverageComplete":true,
        "parameter":[0.,1.],"testedTemporalCells":0,"state":"unresolved"}))
}

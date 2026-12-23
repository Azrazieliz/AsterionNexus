//! Admission and refinement of actual geometric support seats for the
//! independent force observer. The caller passes only the certificate just
//! produced by the native collision verifier on this same retained path.
use super::{BTreeMap,Range,Value,Budget,Result,AtomicBool,bytes,real,size};

pub(super) struct Seat<'a>{pub range:[f64;2],pub pair:[usize;2],pub kind:&'a str,pub covector_axis:Option<usize>,pub covector_world:Option<[f64;3]>,focal_normal_gradient:Option<&'a [Value]>,pub cartesian_face_weights:Option<[Range;3]>,pub deforming_edge_weights:Option<[Range;2]>,pub fixed_world_normal_direction:Option<[f64;3]>,pub rotating_scope:Option<[Option<usize>;2]>,pub independent_body_rotation:Option<Option<usize>>,pub solved_spatial_body:bool,pub body_local_rotor:Option<usize>,pub configuration_rotor:bool,pub bearing_area:Option<[f64;2]>}
impl Seat<'_>{
    pub fn focal_gradient(&self,index:usize,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
        let Some(column)=self.focal_normal_gradient else{return Ok(None);};
        b.charge(12,c)?;
        if column.len()!=n||index>=n{return Err("E_INVARIANT: actual focal gradient must cover the complete motion state".into());}
        let row=column[index].as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual focal normal bounds")?;
        let found=Range::interval(real(&row[0])?,real(&row[1])?);
        if !found.defined{return Err("E_INVARIANT: ordered focal normal bounds".into());}
        Ok(Some(found))
    }
}
pub(super) struct Support<'a>{named:BTreeMap<&'a str,Vec<Seat<'a>>>,signed_windows:BTreeMap<&'a str,Option<[f64;2]>>,pub cuts:Vec<f64>}
impl<'a> Support<'a>{
    pub fn contains(&self,id:&str)->bool{self.named.contains_key(id)}
    // The complete collision proof has already been checked before this
    // support roster is created. Finite laws have no infinite-plane
    // authority beyond their signed clock window.
    pub fn outside_cell(&self,id:&str,u:Range)->bool{
        self.signed_windows.get(id).is_some_and(|phase|phase.is_none_or(|[start,end]|
            u.defined&&(u.high<=start||u.low>=end)))
    }
    pub fn seat(&self,id:&str,u:Range,b:&mut Budget,c:&AtomicBool)->Result<Option<&Seat<'a>>>{
        let Some(seats)=self.named.get(id)else{return Ok(None);};
        b.charge(u64::from(usize::BITS),c)?;
        let at=seats.partition_point(|entry|entry.range[1]<=u.low);
        Ok(seats.get(at).filter(|entry|entry.range[0]<=u.low&&entry.range[1]>=u.high))
    }
    pub fn names(&self)->impl Iterator<Item=&'a str>+'_ {self.named.keys().copied()}
}

pub(super) fn read<'a>(program:&'a Value,inputs:&Value,geometry:&'a Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Support<'a>>>{
    if geometry["schema"]!="asterion.mechanical-collision-verification/1"||geometry["coverageComplete"]!=true||geometry["state"]!="proved"
        ||program["collision"]["allowBoundSurfaceContact"]!=true{
        return Ok(None);
    }
    let windows=super::super::super::collision::contact_windows(&program["collision"],inputs,b,c)?;
    if windows.is_empty(){return Ok(None);}
    let mut support=Support{named:BTreeMap::new(),signed_windows:BTreeMap::new(),cuts:Vec::new()};
    let cut_extent=windows.len().checked_mul(2).and_then(|v|v.checked_add(2))
        .ok_or("E_LIMIT: signed finite load window partition")?;
    b.reserve(bytes(windows.len(),288)?.checked_add(bytes(cut_extent,std::mem::size_of::<f64>())?)
        .and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: actual finite support roster")?)?;
    support.cuts.try_reserve_exact(cut_extent)?;
    support.cuts.extend([0.,1.]);
    for (id,phase) in windows{
        b.charge(16,c)?;
        support.named.insert(id,Vec::new());
        if let Some(range)=phase{support.cuts.extend(range);}
        support.signed_windows.insert(id,phase);
    }
    let Some(pairs)=geometry["pairs"].as_array()else{return Ok(None);};
    for pair in pairs{
        b.charge(16,c)?;
        let indices=&pair["triangles"];
        let pair_key=[size(&indices[0])?,size(&indices[1])?];
        let cells=pair["intervals"].as_array().ok_or("E_INVARIANT: actual finite contact pair intervals")?;
        for cell in cells{
            b.charge(12,c)?;
            let coupled=super::super::super::collision::coupled_lanes(cell,pair,b,c)?;
            for proof in std::iter::once(&cell["exactFiniteLoadSupport"]).chain(coupled){
                if proof.is_null(){continue;}
                let id=proof["constraint"].as_str().ok_or("E_INVARIANT: actual finite support source identity")?;
                let Some(seats)=support.named.get_mut(id)else{continue;};
                let phase=&proof["parameter"];
                let range=[real(&phase[0])?,real(&phase[1])?];
                let kind=proof["kind"].as_str().ok_or("E_INVARIANT: actual finite contact support kind")?;
                if !(0.<=range[0]&&range[0]<range[1]&&range[1]<=1.)||phase!=&cell["parameter"]
                    ||&proof["actualTriangles"]!=indices||proof["forceNotYetProved"]!=true{
                    return Err("E_INVARIANT: genuine finite support receipt matches the borrowed collision cell".into());
                }
                if seats.len()==seats.capacity(){
                    let growth=seats.len().max(4);
                    b.reserve(bytes(growth,std::mem::size_of::<Seat<'_>>())?)?;
                    seats.try_reserve_exact(growth)?;
                }
                if support.cuts.capacity().saturating_sub(support.cuts.len())<2{
                    let growth=support.cuts.len().max(4);
                    b.reserve(bytes(growth,std::mem::size_of::<f64>())?)?;
                    support.cuts.try_reserve_exact(growth)?;
                }
                let axis=&proof["uniformNormalCovectorAxis"];
                let covector_axis=if axis.is_null(){None}else{
                    let axis=size(axis)?;
                    if axis>2{return Err("E_INVARIANT: actual finite normal covector axis".into());}
                    Some(axis)
                };
                if kind=="exact-moving-open-patch-with-uniform-normal-covector"&&covector_axis.is_none(){
                    return Err("E_INVARIANT: distributed normal load seat lacks its actual uniform covector".into());
                }
                if kind==super::super::super::collision::FINITE_CLOCK_FOCAL_KIND&&
                    !super::super::super::collision::focal_receipt_matches_cell(proof,cell,pair,b,c)?{
                    return Err("E_INVARIANT: focal dual must consume original signed finite support".into());
                }
                if matches!(kind,super::super::super::collision::FINITE_CLOCK_PATCH_KIND|
                    super::super::super::collision::FINITE_CLOCK_CLIPPED_PATCH_KIND)&&
                    !super::super::super::collision::articulated_patch_receipt_matches_cell(proof,cell,pair,b,c)?{
                    return Err("E_INVARIANT: articulated distributed load must consume its actual signed material nesting".into());
                }
                if kind==super::super::super::collision::FINITE_ROTATING_DEFORMING_BEARING_KIND&&
                    !super::super::super::collision::rotating_bearing_receipt_matches_cell(proof,cell,b,c)?{
                    return Err("E_INVARIANT: rotating distributed load must consume its actual finite metric footprint and uniform work".into());
                }
                let coupled=super::super::super::collision::coupled_kind(kind).is_some();
                let cartesian_face_weights=if coupled||matches!(kind,super::super::super::collision::FINITE_CARTESIAN_FACE_SLIDE_KIND|
                    super::super::super::collision::FINITE_OBLIQUE_FACE_SLIDE_KIND|super::super::super::collision::FINITE_ROTATING_FACE_SLIDE_KIND|
                    super::super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|super::super::super::collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND){
                    if !coupled&&!super::super::super::collision::sliding_fixed_normal_face_receipt_matches_cell(proof,cell,pair,b,c)?{
                        return Err("E_INVARIANT: actual signed fixed-normal focal slip and finite load seat must match original finite geometry".into());
                    }
                    let values=proof["actualSlidingFaceMaterialWeights"].as_array().ok_or("E_INVARIANT: actual directed moving material weights")?;
                    let mut row=[Range::exact(0.);3];
                    for (value,out) in values.iter().zip(&mut row){*out=Range::interval(real(&value[0])?,real(&value[1])?);}
                    Some(row)
                }else{None};
                let deforming_edge_weights=super::super::super::collision::deforming_edge_weights(proof,cell,b,c)?;
                let fixed_world_normal_direction=if coupled&&proof["lawUsesExplicitWorldNormalDirection"]==true||kind==super::super::super::collision::FINITE_OBLIQUE_FACE_SLIDE_KIND{
                    let d=proof["actualFixedWorldNormalDirection"].as_array().filter(|v|v.len()==3)
                        .ok_or("E_INVARIANT: actual signed material face direction extent")?;
                    Some([real(&d[0])?,real(&d[1])?,real(&d[2])?])
                }else{None};
                let rotating_scope=if matches!(kind,super::super::super::collision::FINITE_ROTATING_FACE_SLIDE_KIND|
                    super::super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|super::super::super::collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND){
                    let axes=&proof["actualCoRotatingMaterialFrame"]["rotationAndLocalNormalAxes"];
                    Some([(!axes[0].is_null()).then(||size(&axes[0])).transpose()?,Some(size(&axes[1])?)])
                }else{None};
                let independent_body_rotation=if kind==super::super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND{
                    let axis=&proof["actualCoRotatingMaterialFrame"]["independentWorldBodyRotationAxis"];
                    Some((!axis.is_null()).then(||size(axis)).transpose()?)
                }else{None};
                let solved_spatial_body=independent_body_rotation==Some(None)&&
                    proof["actualCoRotatingMaterialFrame"]["originalIndependentSolvedProperSpatialBody"]==true;
                let body_local_rotor=if kind==super::super::super::collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND{
                    Some(size(&proof["actualCoRotatingMaterialFrame"]["bodyLocalRotorAxis"])?)
                }else{None};
                let configuration_rotor=body_local_rotor.is_some()&&proof["actualCoRotatingMaterialFrame"]["actualConfigurationDrivenLocalRotor"]==true;
                let covector_world=super::super::super::collision::finite_edge_receipt_covector(proof,b,c)?;
                let focal_normal_gradient=if coupled||matches!(kind,super::super::super::collision::FINITE_CLOCK_FOCAL_KIND|
                    super::super::super::collision::FINITE_ROTATING_DEFORMING_BEARING_KIND|
                    super::super::super::collision::FINITE_CLOCK_PATCH_KIND|super::super::super::collision::FINITE_CLOCK_CLIPPED_PATCH_KIND|
                    super::super::super::collision::FINITE_CARTESIAN_FACE_SLIDE_KIND|super::super::super::collision::FINITE_OBLIQUE_FACE_SLIDE_KIND|super::super::super::collision::FINITE_ROTATING_FACE_SLIDE_KIND|
                    super::super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|super::super::super::collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND){
                    Some(proof["focalNormalGradientBounds"].as_array().ok_or("E_INVARIANT: actual focal normal column")?.as_slice())
                }else{None};
                let bearing=&proof["bearingFootprint"];
                let bearing_area=if bearing.is_null(){None}else{
                    let patch=&cell["coplanarContactWitness"];
                    if &patch["bearingFootprint"]!=bearing||patch["admittedConstraint"]!=proof["constraint"]||
                        patch["authorization"]!="exact-authored-boundary-law"||
                        bearing["scope"]!="certified-geometric-overlap-not-identified-loaded-area"||
                        size(&bearing["projectionAxis"])?!=size(&patch["planeAxis"])?||
                        !matches!(bearing["method"].as_str(),Some("directed-moving-convex-clipping"|"directed-inner-square-and-outer-face-areas"|"source-constant-material-nesting-and-world-cross-product"|"directed-support-material-chart-clipping-and-world-area"))||
                        !matches!(bearing["metricFrame"].as_str(),Some("original-world"|"source-correlated-world-translation"|"proved-prescribed-orthogonal-reference"|"source-basis-articulated-world-metric")){
                        return Err("E_INVARIANT: load seat footprint must match the original signed metric overlap".into());
                    }
                    let area=bearing["areaSquareMetres"].as_array().filter(|v|v.len()==2)
                        .ok_or("E_INVARIANT: metric overlap area bound")?;
                    let [low,high]=[real(&area[0])?,real(&area[1])?];
                    if low<=0.||high<low{return Err("E_INVARIANT: bounded positive real bearing footprint area".into());}
                    Some([low,high])
                };
                seats.push(Seat{range,pair:pair_key,kind,covector_axis,covector_world,focal_normal_gradient,cartesian_face_weights,deforming_edge_weights,fixed_world_normal_direction,rotating_scope,independent_body_rotation,solved_spatial_body,body_local_rotor,configuration_rotor,bearing_area});
                support.cuts.extend(range);
            }
        }
    }
    let charged=|n:usize|->Result<u64>{Ok(u64::try_from(n)?.checked_mul(u64::from(usize::BITS)).ok_or("E_LIMIT: actual finite support ordering")?)};
    b.charge(charged(support.cuts.len())?,c)?;
    support.cuts.sort_unstable_by(f64::total_cmp);support.cuts.dedup();
    if support.cuts.len().saturating_sub(1)>maximum{return Ok(None);}
    for seats in support.named.values_mut(){
        b.charge(charged(seats.len())?,c)?;
        seats.sort_unstable_by(|a,z|a.range[0].total_cmp(&z.range[0]));
        if seats.windows(2).any(|p|p[0].range[1]>p[1].range[0]){
            return Err("E_INVARIANT: one actual finite support identity cannot occupy overlapping collision cells".into());
        }
    }
    Ok(Some(support))
}

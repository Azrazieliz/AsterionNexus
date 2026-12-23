//! Construct the explicitly authorized new face of a half-space/solid
//! intersection. An observed pre-existing surface is never claimed here.
use super::{count,rows,uid,vector,Plane,Point};
use crate::{native_geometry::orientation_2d,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Flat=[f64;2];
#[path="owned_surface_cap_arrangement.rs"]mod arrangement;

pub(super) struct Scope<'a>{
    label:&'a str,material:usize,maximum_vertices:usize,maximum_chords:Option<usize>,minimum:Flat,maximum:Flat,
}
impl<'a> Scope<'a>{
    pub(super) fn parse(scope:&'a Value,catalog:&Value)->Result<Self>{
        if scope["schema"]!="asterion.constructed-metric-plane-cap/1"{
            return Err("E_TYPE: explicit newly constructed solid-cap authority and atlas rectangle".into());
        }
        let label=scope["faceLabel"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: authorized name for the new planar face")?;
        let material=count(&scope["material"])?;
        if rows(catalog,"materials")?.get(material).is_none(){
            return Err("E_SCOPE: selected cap material is not in the actual native catalog".into());
        }
        let extent=count(&scope["maximumBoundaryVertices"])?;
        let rectangle=scope["uvRectangle"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: explicit UV atlas rectangle for the constructed face")?;
        let minimum=vector::<2>(&rectangle[0])?;let maximum=vector::<2>(&rectangle[1])?;
        if extent<3||(0..2).any(|axis|minimum[axis]>=maximum[axis]){
            return Err("E_SCOPE: positive cap vertex and atlas scope".into());
        }
        let maximum_chords=scope.get("maximumArrangementChords").filter(|v|!v.is_null()).map(count).transpose()?;
        if maximum_chords==Some(0){return Err("E_TYPE: positive independent cap arrangement chord grant".into());}
        Ok(Self{label,material,maximum_vertices:extent,maximum_chords,minimum,maximum})
    }
}

pub(super) fn outward(plane:Plane,side:Ordering)->Result<(Point,usize,f64)>{
    let mut normal=match plane{Plane::Axis{axis,..}=>{let mut n=[0.;3];n[axis]=1.;n},Plane::Oblique{normal,..}=>normal};
    let axis=(0..3).max_by(|&a,&z|normal[a].abs().total_cmp(&normal[z].abs())).ok_or("E_TYPE: actual cap normal")?;
    let scale=normal[axis].abs();
    if scale==0.{return Err("E_TYPE: nonzero cap normal".into());}
    normal=normal.map(|v|v/scale);
    let inverse=normal.iter().map(|v|v*v).sum::<f64>().sqrt().recip();
    let outward=if side==Ordering::Less{1.}else{-1.};
    normal=normal.map(|v|v*inverse*outward);
    Ok((normal,axis,normal[axis].signum()))
}
pub(super) fn project(p:Point,axis:usize,sign:f64)->Flat{[p[(axis+1)%3],sign*p[(axis+2)%3]]}
fn opposite(a:Ordering,z:Ordering)->bool{matches!((a,z),(Ordering::Less,Ordering::Greater)|(Ordering::Greater,Ordering::Less))}
fn between(a:Flat,z:Flat,v:Flat)->bool{(0..2).all(|axis|v[axis]>=a[axis].min(z[axis])&&v[axis]<=a[axis].max(z[axis]))}
fn meets(a:Flat,z:Flat,p:Flat,q:Flat,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let d=orientation_2d([a,z,p],b,c)?;let e=orientation_2d([a,z,q],b,c)?;
    let f=orientation_2d([p,q,a],b,c)?;let g=orientation_2d([p,q,z],b,c)?;
    Ok(opposite(d,e)&&opposite(f,g)||d==Ordering::Equal&&between(a,z,p)||e==Ordering::Equal&&between(a,z,q)
        ||f==Ordering::Equal&&between(p,q,a)||g==Ordering::Equal&&between(p,q,z))
}
pub(crate) fn triangulate(points:&[Flat],b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    let n=points.len();
    if n<3{return Err("E_TOPOLOGY: at least three distinct cap boundary vertices".into());}
    for i in 0..n{
        let a=points[i];let z=points[(i+1)%n];
        if a==z{return Err("E_TOPOLOGY: canonical projection of cap boundary contains a zero edge".into());}
        let previous=points[(i+n-1)%n];
        if orientation_2d([previous,a,z],b,c)?==Ordering::Equal&&
            (between(previous,a,z)||between(a,z,previous)){
            return Err("E_TOPOLOGY: cap loop backtracks along an adjacent edge".into());
        }
        for j in i+2..n{
            b.charge(4,c)?;
            if i==0&&j+1==n{continue;}
            if meets(a,z,points[j],points[(j+1)%n],b,c)?{
                return Err("E_TOPOLOGY: cap boundary not one simple projected polygon".into());
            }
        }
    }
    let mut cycle=(0..n).collect::<Vec<_>>();let mut triangles=Vec::new();triangles.try_reserve_exact(n-2)?;
    while cycle.len()>3{
        let mut ear=None;
        for i in 0..cycle.len(){
            let tri=[cycle[(i+cycle.len()-1)%cycle.len()],cycle[i],cycle[(i+1)%cycle.len()]];
            let [a,z,q]=tri.map(|k|points[k]);
            if orientation_2d([a,z,q],b,c)?!=Ordering::Greater{continue;}
            let mut occupied=false;
            for k in cycle.iter().copied().filter(|k|!tri.contains(k)){
                b.charge(5,c)?;
                let p=points[k];
                if orientation_2d([a,z,p],b,c)?!=Ordering::Less&&orientation_2d([z,q,p],b,c)?!=Ordering::Less&&
                    orientation_2d([q,a,p],b,c)?!=Ordering::Less{occupied=true;break;}
            }
            if !occupied{ear=Some((i,tri));break;}
        }
        let (i,t)=ear.ok_or("E_UNIDENTIFIED: cannot orient or triangulate the actual scoped cap polygon without a topology compromise")?;
        triangles.push(t);cycle.remove(i);
    }
    let last=[cycle[0],cycle[1],cycle[2]];
    if orientation_2d(last.map(|k|points[k]),b,c)?!=Ordering::Greater{
        return Err("E_UNIDENTIFIED: constructed cap has no final outward nondegenerate face".into());
    }
    triangles.push(last);Ok(triangles)
}

pub(super) struct Constructed{
    pub(super) vertices:Vec<Value>,pub(super) faces:Vec<[usize;3]>,pub(super) labels:Vec<Value>,
    pub(super) material:Value,pub(super) chart:Value,pub(super) provenance:Vec<Value>,
    pub(super) ownership:Option<Value>,pub(super) receipt:Value,
}
pub(super) fn construct(scope:&Scope<'_>,cap:&Value,part:&Value,plane:Plane,side:Ordering,paths:&[Value],points:&[Point],topology:&[u64],
    boundary_source:&BTreeMap<u64,BTreeSet<u64>>,first_face:usize,next_uv:u64,cap_vertex_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Constructed>{
    if paths.is_empty()||paths.iter().any(|v|v["closed"]!=true){
        return Err("E_TOPOLOGY: solid intersection needs actual closed, disjoint section contours".into());
    }
    let count=paths.iter().try_fold(0usize,|sum,path|->Result<usize>{
        b.charge(6,c)?;
        let points=rows(path,"topologyVerticesInOrder")?;
        let n=points.len().checked_sub(1).filter(|n|*n>=3).ok_or("E_TOPOLOGY: complete closed cut loop")?;
        if points.first()!=points.last(){return Err("E_INTEGRITY: exact measured closed cap loop".into());}
        sum.checked_add(n).ok_or_else(||"E_LIMIT: combined actual cap boundary extent".into())
    })?;
    if count>scope.maximum_vertices||count>cap_vertex_limit{return Err("E_LIMIT: admitted cap boundary/render vertex count".into());}
    let policy_bytes=crate::native_program::value_bytes(cap,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let per_vertex=policy_bytes.checked_add(8192).ok_or("E_LIMIT: actual cap workspace and face-role metadata")?;
    let amount=u64::try_from(count)?.checked_mul(per_vertex).and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: actual cap workspaces")?;
    b.reserve(amount)?;
    let mut ids=Vec::new();ids.try_reserve_exact(count)?;
    let mut rings=Vec::new();rings.try_reserve_exact(paths.len())?;
    for path in paths{
        let raw=rows(path,"topologyVerticesInOrder")?;
        let start=ids.len();
        // Reverse the true clipped-side winding so every new face joins
        // its corresponding material side with opposite incidence.
        for id in raw[..raw.len()-1].iter().rev(){b.charge(6,c)?;ids.push(uid(id)?);}
        rings.push((start,ids.len()));
    }
    let unique=ids.iter().copied().collect::<BTreeSet<_>>();
    if unique.len()!=count{return Err("E_TOPOLOGY: repeated exact topological cap vertex".into());}
    let mut render=BTreeMap::new();
    for (index,id) in topology.iter().copied().enumerate(){
        b.charge(8,c)?;
        if unique.contains(&id){render.entry(id).or_insert(index);}
    }
    let (normal,axis,sign)=outward(plane,side)?;
    let mut xy=Vec::new();xy.try_reserve_exact(count)?;
    let mut lower=[f64::INFINITY;2];let mut upper=[f64::NEG_INFINITY;2];
    for id in &ids{
        b.charge(8,c)?;
        let p=project(points[*render.get(id).ok_or("E_BINDING: actual cut loop point")?],axis,sign);
        for k in 0..2{lower[k]=lower[k].min(p[k]);upper[k]=upper[k].max(p[k]);}xy.push(p);
    }
    let faces=if rings.len()==1{triangulate(&xy,b,c)?}
        else{arrangement::triangulate(&xy,&rings,scope.maximum_chords.ok_or(
            "E_SCOPE: multiple closed trim loops require a signed planar chord budget")?,b,c)?};
    let rectangle=|p:Flat|->Result<Flat>{
        let out=std::array::from_fn(|k|scope.minimum[k]+(scope.maximum[k]-scope.minimum[k])*(p[k]-lower[k])/(upper[k]-lower[k]));
        if out.iter().any(|v|!v.is_finite()||v.abs()>f32::MAX as f64){return Err("E_NUMERIC: representable constructed cap atlas coordinates".into());}
        Ok(out)
    };
    let mut uv=Vec::new();uv.try_reserve_exact(count)?;
    for &p in &xy{b.charge(8,c)?;uv.push(rectangle(p)?);}
    let (mut vertices,mut provenance)=(Vec::new(),Vec::new());
    vertices.try_reserve_exact(count)?;provenance.try_reserve_exact(faces.len())?;
    for (i,&id) in ids.iter().enumerate(){
        b.charge(12,c)?;
        let source=*render.get(&id).ok_or("E_BINDING: cap vertex lacks corresponding exact clipped edge")?;
        let texture_id=next_uv.checked_add(u64::try_from(i)?).ok_or("E_LIMIT: fresh cap texture identity")?;
        vertices.push(json!({"point":points[source],"normal":normal,"uv":uv[i],"topology":id,"uvId":texture_id,"renderSource":source}));
    }
    for &f in &faces{
        for converted in [false,true]{
            let cast=|x:Flat|if converted{x.map(|v|f64::from(v as f32))}else{x};
            if orientation_2d(f.map(|i|cast(uv[i])),b,c)?!=Ordering::Greater{
                return Err("E_UNIDENTIFIED: cap atlas becomes degenerate or reverses after conventional encoding".into());
            }
        }
        let mut ancestors=BTreeSet::new();
        for local in f{
            for id in boundary_source.get(&ids[local]).ok_or("E_EVIDENCE: clipped face boundary ancestry for constructed cap")?{
                b.charge(8,c)?;if ancestors.insert(*id){b.reserve(64)?;}
            }
        }
        if ancestors.is_empty(){return Err("E_EVIDENCE: constructed cap has no actual adjacent source boundary".into());}
        provenance.push(json!(ancestors));
    }
    let labels=vec![json!(scope.label);faces.len()];
    let ownership=if part["faceOwnership"].is_null(){
        if !cap["faceOwnership"].is_null(){return Err("E_SCOPE: cannot add an unrelated ownership channel through a cap".into());}None
    }else{
        let roles=rows(cap,"faceOwnership")?;
        let mut seen=BTreeSet::new();
        if roles.is_empty(){return Err("E_SCOPE: constructed faces need explicitly authorized role ownership".into());}
        for role in roles{
            b.charge(4,c)?;
            if !seen.insert(role.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact authorized owner role")?){
                return Err("E_SCOPE: unique cap owner roles".into());
            }
        }
        Some(json!(roles))
    };
    let chart=json!({"firstFace":first_face,"faceCount":faces.len(),"sourceFaces":provenance,"constructedFromCutBoundary":true,
        "parameterization":"orthogonal-coordinate-projection-to-authorized-atlas-rectangle","uvRectangle":cap["uvRectangle"]});
    let receipt=json!({"state":"constructed-not-observed","material":scope.material,"faceLabel":scope.label,
         "firstFace":first_face,"faces":faces.len(),"nativeAtlasVertices":count,"normal":normal,"sectionLoops":rings.len(),
        "nativePlanarArrangement":rings.len()>1,
        "boundarySourcesAreObservedCapEvidence":false,"freshFacesArePlanarConstruction":true});
    Ok(Constructed{vertices,faces,labels,material:json!(scope.material),chart,provenance,ownership,receipt})
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn fitted_points_can_share_an_original_triangle_and_refine_both_sides_of_a_new_interior_edge(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let vertices=(0..3).map(|i|json!({"point":point[i],"uv":[point[i][0],point[i][1]],
            "renderSource":i,"topology":i,"uvId":i,"normal":[0.,0.,1.]})).collect();
        let mut cap=Constructed{vertices,faces:vec![[0,1,2]],labels:vec![json!("cap")],
            material:json!(0),chart:json!({"firstFace":0}),provenance:vec![json!([5,6])],ownership:None,receipt:json!({})};
        let pin=|id:&str,point:Point|super::super::cap_fit::Pin{id:id.to_owned(),point,
            joints:BTreeMap::from([(0,0.75),(1,0.25)]),corrective:Vec::new(),fit_observation:json!({})};
        refine(&mut cap,vec![pin("larger",[0.5,0.25,0.]),pin("shared-edge",[0.25,0.125,0.])],
            Plane::Axis{axis:2,bound:0.},Ordering::Less,3,0,&mut b,&c).unwrap();
        assert_eq!(cap.faces.len(),5);
        assert_eq!(cap.vertices.len(),5);
        let true_boundary=[[0,1],[1,2],[0,2]];
        let edges=super::super::boundary_weld::incidence(&cap.faces.iter().map(|f|f.map(|i|i as u64)).collect::<Vec<_>>(),&mut b,&c).unwrap();
        assert!(true_boundary.iter().all(|edge|edges[edge].len()==1));
        assert_eq!(edges.iter().filter(|(_,uses)|uses.len()==1).count(),3);
        assert_eq!(cap.vertices[4]["ancestrySources"],json!([0,1,2]));
        assert_eq!(cap.vertices[4]["ancestryWeights"],json!([0.625,0.25,0.125]));
    }
    #[test]
    fn exact_triangulation_keeps_a_concave_notch_and_rejects_crossed_cut(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let notch=[[0.,0.],[3.,0.],[3.,3.],[2.,3.],[2.,1.],[1.,1.],[1.,3.],[0.,3.]];
        let tris=triangulate(&notch,&mut b,&c).unwrap();
        assert_eq!(tris.len(),6);
        for triangle in tris{
            let [a,z,q]=triangle.map(|v|notch[v]);
            let p=[1.5,2.];
            assert!([[a,z,p],[z,q,p],[q,a,p]].into_iter().any(|side|
                orientation_2d(side,&mut b,&c).unwrap()==Ordering::Less));
        }
        assert!(triangulate(&[[0.,0.],[3.,3.],[0.,3.],[3.,0.]],&mut b,&c).is_err());
    }
}

/// Introduce actual material samples without changing source seam incidence
/// or any original corner. Every child is an exact planar subdivision in
/// both native and conventional geometric domains.
fn insert_material_point(current:&[[usize;3]],cap:&Constructed,point:Point,id:usize,axis:usize,sign:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    use crate::native_geometry::exact_triangle_weights;
    let mut matched=Vec::new();
    let mut ownership=None;
    let mut next=Vec::new();next.try_reserve_exact(current.len().checked_add(2).ok_or("E_LIMIT: fitted cap subdivision faces")?)?;
    let uv_new=vector::<2>(&cap.vertices[id]["uv"])?;
    for (face,&tri) in current.iter().enumerate(){
        b.charge(32,c)?;
        let mut positions=[[0.;3];3];
        let mut uv=[[0.;2];3];
        for i in 0..3{positions[i]=vector::<3>(&cap.vertices[tri[i]]["point"])?;uv[i]=vector::<2>(&cap.vertices[tri[i]]["uv"])?;}
        let Some(weights)=exact_triangle_weights(point,positions,b,c)?else{next.push(tri);continue;};
        let zeros=(0..3).filter(|&j|weights[j][1]==0.).collect::<Vec<_>>();
        if weights.iter().any(|w|w[0]==0.&&w[1]!=0.)||zeros.len()>1{
            return Err("E_UNIDENTIFIED: duplicate or unresolved actual fitted cap point in current topology".into());
        }
        let edge=zeros.first().map(|j|{
            let (a,z)=(tri[(j+1)%3],tri[(j+2)%3]);[a.min(z),a.max(z)]
        });
        if ownership.is_some_and(|known|known!=edge)||matched.len()==2||edge.is_none()&&!matched.is_empty(){
            return Err("E_TOPOLOGY: new fitted cap point spans conflicting material faces".into());
        }
        ownership=Some(edge);matched.push(face);
        for j in 0..3{
            let k=(j+1)%3;let opposite=(j+2)%3;
            if zeros.first()==Some(&opposite){continue;}
            let cast=|p:Flat|p.map(|v|f64::from(v as f32));
            if orientation_2d([positions[j],positions[k],point].map(|p|project(p,axis,sign)),b,c)?!=Ordering::Greater
                ||orientation_2d([uv[j],uv[k],uv_new],b,c)?!=Ordering::Greater
                ||orientation_2d([uv[j],uv[k],uv_new].map(cast),b,c)?!=Ordering::Greater{
                return Err("E_EXPORT: independent fit anchor would fold the actual native or portable cap chart".into());
            }
            next.push([tri[j],tri[k],id]);
        }
    }
    let count=match ownership{Some(Some(_))=>2,Some(None)=>1,None=>0};
    if count==0||matched.len()!=count||current.len().checked_add(2)!=Some(next.len()){
        return Err("E_TOPOLOGY: exact interior placement did not preserve the complete active material triangulation".into());
    }
    Ok(next)
}
pub(super) fn refine(cap:&mut Constructed,pins:Vec<super::cap_fit::Pin>,plane:Plane,side:Ordering,next_top:u64,next_uv:u64,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let original_vertices=cap.vertices.len();
    let (normal,axis,sign)=outward(plane,side)?;
    let grant=u64::try_from(cap.faces.len())?.checked_mul(384)
        .and_then(|v|v.checked_add(u64::try_from(pins.len()).ok()?.checked_mul(12288)?))
        .ok_or("E_LIMIT: actual fitted planar cap faces and portable ancestry")?;
    b.reserve(grant)?;
    let cap_triangles=cap.faces.iter().map(|f|Ok([
        vector::<3>(&cap.vertices[f[0]]["point"])?,
        vector::<3>(&cap.vertices[f[1]]["point"])?,
        vector::<3>(&cap.vertices[f[2]]["point"])?,
    ])).collect::<Result<Vec<_>>>()?;
    let mut resolved=BTreeMap::<usize,Vec<(super::cap_fit::Pin,[f64;3])>>::new();
    for pin in pins{
        let mut hit=None;
        for (face,&tri) in cap_triangles.iter().enumerate(){
            b.charge(16,c)?;
            if let Some(weights)=super::cap_fit::coordinates(&pin,tri,b,c)?{
                if hit.replace((face,weights)).is_some(){return Err("E_BINDING: fitted cap point belongs to overlapping planar source faces".into());}
            }
        }
        let (face,weights)=hit.ok_or("E_EVIDENCE: independently supported fit anchor not found in the actual section")?;
        resolved.entry(face).or_default().push((pin,weights));
    }
    let old_labels=std::mem::take(&mut cap.labels);
    let old_sources=std::mem::take(&mut cap.provenance);
    let mut witnesses=Vec::new();
    for (face,old) in std::mem::take(&mut cap.faces).into_iter().enumerate(){
        b.charge(16,c)?;
        let first=cap.faces.len();
        let mut descendants=vec![old];
        for (pin,weights) in resolved.remove(&face).unwrap_or_default(){
            let mut u=[[0.;2];3];let mut refs=[0usize;3];
            for i in 0..3{u[i]=vector::<2>(&cap.vertices[old[i]]["uv"])?;refs[i]=count(&cap.vertices[old[i]]["renderSource"])?;}
            let coordinate:[f64;2]=std::array::from_fn(|k|(0..3).map(|i|u[i][k]*weights[i]).sum());
            let i=cap.vertices.len();let inserted=i.checked_sub(original_vertices).ok_or("E_INVARIANT: cap interior insertion count")?;
            let topology=next_top.checked_add(u64::try_from(inserted)?).ok_or("E_LIMIT: exact new cap material topology identity")?;
            let uv=next_uv.checked_add(u64::try_from(i)?).ok_or("E_LIMIT: new cap atlas identity")?;
            cap.vertices.push(json!({"point":pin.point,"normal":normal,"uv":coordinate,"topology":topology,"uvId":uv,
                "ancestrySources":refs,"ancestryWeights":weights,"fitSkin":{"jointIndices":pin.joints.keys().collect::<Vec<_>>(),
                "weights":pin.joints.values().collect::<Vec<_>>()},"correctiveBindDeltasMetres":pin.corrective}));
            b.charge(u64::try_from(descendants.len())?.checked_mul(16).ok_or("E_LIMIT: fitted interior point current triangle walk")?,c)?;
            descendants=insert_material_point(&descendants,cap,pin.point,i,axis,sign,b,c)?;
            witnesses.push(json!({"anchor":pin.id,"fitObservation":pin.fit_observation,"newTopologyVertex":topology,
                "exactMaterialPoint":pin.point,"originalBoundarySources":refs,"sourceFaceLocalIndex":face}));
        }
        cap.faces.extend(descendants);
        for _ in first..cap.faces.len(){
            let amount=crate::native_program::value_bytes(&old_sources[face],b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(amount.checked_add(256).ok_or("E_LIMIT: refined cap lineage retained storage")?)?;
            cap.labels.push(old_labels[face].clone());cap.provenance.push(old_sources[face].clone());
        }
    }
    if !resolved.is_empty(){return Err("E_INVARIANT: fitted cap anchor incidence not applied".into());}
    cap.chart["sourceFaces"]=json!(&cap.provenance);cap.chart["faceCount"]=json!(cap.faces.len());
    cap.receipt["faces"]=json!(cap.faces.len());cap.receipt["nativeAtlasVertices"]=json!(cap.vertices.len());
    cap.receipt["independentlyFittedInteriorMaterialVertices"]=json!(witnesses);
    Ok(())
}

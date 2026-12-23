//! One owner-aligned OBJ pose, not a motion export. A tracked XY displacement
//! drives a compact column of positions in the original geometry. The wire
//! views show both sides; they make no material, visibility or contact claim.
use super::*;
use crate::knowledge_proportions::MotionMesh;

type Point=[f64;3];
const SIDE:usize=160;
const BYTES:usize=4*SIDE*SIDE;
const ALIGNMENT:&str="front-x-right-y-up-z-depth";

fn sub(a:Point,z:Point)->Point{std::array::from_fn(|k|a[k]-z[k])}
fn cross(a:Point,z:Point)->Point{
    std::array::from_fn(|k|a[(k+1)%3]*z[(k+2)%3]-a[(k+2)%3]*z[(k+1)%3])
}
fn dot(a:Point,z:Point)->f64{a[0]*z[0]+a[1]*z[1]+a[2]*z[2]}

#[derive(Clone,Copy)]
struct Vertex{rest:Point,posed:Point,w:f64}

fn check_face([a,b,c]:[Vertex;3],bound:f64)->Result<()>{
    let u=sub(b.rest,a.rest);let v=sub(c.rest,a.rest);
    let n=cross(u,v);let area2=dot(n,n);
    if !area2.is_finite()||area2<=64.*f64::EPSILON*dot(u,u)*dot(v,v){
        return Err("E_TOPOLOGY: degenerate or unstable triangle in the original surface".into())
    }
    // Each corner receives its own constant weight times the same delta.
    // Thus the quadratic cross term in delta vanishes. Bound the signed
    // area on the original face plane for the ENTIRE Hermite hull, not
    // only at this pose. This is local, not a self-intersection test.
    let axis=|e:Point|(c.w-a.w)*dot(n,cross(u,e))+(b.w-a.w)*dot(n,cross(e,v));
    let drift=bound*axis([1.,0.,0.]).hypot(axis([0.,1.,0.]));
    let actual=dot(n,cross(sub(b.posed,a.posed),sub(c.posed,a.posed)));
    if !(area2-drift>64.*f64::EPSILON*area2&&actual>0.){
        return Err("E_RANGE: a triangle could turn over. Lower strength or move the affected area".into())
    }
    Ok(())
}

struct Wire{rgba:Vec<u8>,sin:f64,cos:f64}
impl Wire{
    fn new(yaw:f64)->Result<Self>{
        let mut rgba=Vec::new();rgba.try_reserve_exact(BYTES)?;
        for _ in 0..SIDE*SIDE{rgba.extend_from_slice(&[13,14,19,255]);}
        let (sin,cos)=yaw.to_radians().sin_cos();
        Ok(Self{rgba,sin,cos})
    }
    fn project(&self,[x,y,z]:Point)->XY{
        // Rotate the inspection camera only. A shared projected scale
        // encloses even the diagonal of the unit cube at any yaw.
        let mid=(SIDE-1)as f64*0.5;
        let scale=(SIDE-4)as f64/std::f64::consts::SQRT_2;
        [mid+scale*(self.cos*(x-0.5)+self.sin*z),mid+scale*(y-0.5)]
    }
    fn edge(&mut self,a:Point,z:Point,moved:bool,b:&mut Budget<'_>)->Result<()>{
        let p=self.project(a);let q=self.project(z);
        let steps=(p[0]-q[0]).abs().max((p[1]-q[1]).abs()).ceil().max(1.)as usize;
        if steps>SIDE{return Err("E_FRAME: edge outside the Motion view".into())}
        b.charge(64+48*steps as u64,0)?;
        let color=if moved{[195,176,246]}else{[133,146,167]};
        for i in 0..=steps{
            let t=i as f64/steps as f64;
            let coord=|j:usize|(p[j]+t*(q[j]-p[j])).round()as usize;
            let (x,y)=(coord(0),coord(1));
            if x>=SIDE||y>=SIDE{return Err("E_FRAME: invalid inspection projection".into())}
            let offset=4*(y*SIDE+x);
            if moved||self.rgba[offset]!=195{self.rgba[offset..offset+3].copy_from_slice(&color);}
        }
        Ok(())
    }
}

pub(super) fn pose(raw:&Value,field:&Field,bound:f64,b:&mut Budget<'_>)->Result<(usize,Vec<u8>,Vec<u8>,Value)>{
    let yaw=number(&raw["yaw"])?;
    if raw["alignment"]!=ALIGNMENT||!(-90.0..=90.).contains(&yaw){
        return Err("E_FRAME: choose an aligned XYZ surface and a front or side view".into())
    }
    let mesh=MotionMesh::read(raw,b)?;
    let memory=(mesh.count as u64).checked_mul(std::mem::size_of::<Vertex>()as u64)
        .and_then(|v|v.checked_add((8*BYTES+65536)as u64)).ok_or("E_LIMIT: Motion surface bytes")?;
    if memory>b.limits.memory_bytes||(4*BYTES)as u64>b.limits.output_bytes.saturating_sub(b.output_bytes){
        return Err("E_RESOURCE_EXHAUSTED: both source and posed wire views must fit".into())
    }
    let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
    for item in mesh.vertices(){
        b.charge(64,0)?;
        let p=item?;
        for k in 0..3{lo[k]=lo[k].min(p[k]);hi[k]=hi[k].max(p[k]);}
    }
    let extent=sub(hi,lo);
    let span=extent.into_iter().fold(0f64,f64::max);
    if !span.is_normal()||extent.iter().any(|v|*v<=span*64.*f64::EPSILON){
        return Err("E_SHAPE: Motion surface needs distinct horizontal, vertical and depth extents".into())
    }
    let mut vertices=Vec::<Vertex>::new();vertices.try_reserve_exact(mesh.count)?;
    let mut affected=0usize;let mut changed=0usize;
    for item in mesh.vertices(){
        b.charge(256,0)?;
        let p=item?;
        let [x,y,z]:Point=std::array::from_fn(|k|(p[k]-0.5*(hi[k]+lo[k]))/span);
        let xy=[0.5+x,0.5-y];let w=field.weight(xy);let out=field.apply(xy);
        if w>0.{affected+=1;}
        if xy!=out{changed+=1;}
        vertices.push(Vertex{rest:[xy[0],xy[1],z],posed:[out[0],out[1],z],w});
    }
    if affected==0{return Err("E_EVIDENCE: no surface positions inside the selected area. Move or enlarge it".into())}
    let mut before=Wire::new(yaw)?;let mut after=Wire::new(yaw)?;
    let mut face=[0usize;3];let mut corners=0;let mut faces=0;
    for item in mesh.incidence(){
        let vertex=item?;
        if vertex!=0{
            if corners>=3{return Err("E_TOPOLOGY: use an already triangulated OBJ, not a guessed polygon fan".into())}
            face[corners]=vertex-1;corners+=1;continue
        }
        b.charge(1024,0)?;
        if corners!=3||face.iter().any(|i|*i>=vertices.len()){
            return Err("E_TOPOLOGY: invalid triangle reference".into())
        }
        let tri=face.map(|i|vertices[i]);
        check_face(tri,bound)?;
        for j in 0..3{
            let a=tri[j];let z=tri[(j+1)%3];
            before.edge(a.rest,z.rest,false,b)?;
            after.edge(a.posed,z.posed,a.rest!=a.posed||z.rest!=z.posed,b)?;
        }
        corners=0;faces+=1;
    }
    if corners!=0||faces!=mesh.faces||vertices.len()!=mesh.count{return Err("E_BINDING: surface changed while inspecting".into())}
    Ok((SIDE,before.rgba,after.rgba,json!({"kind":"surface","alignment":ALIGNMENT,"yaw":yaw,
        "positions":mesh.count,"faces":faces,"affectedVertices":affected,"changedVertices":changed,
        "depthUnchanged":true,"localOrientationCheckedAcrossPath":true,"selfIntersectionVerified":false,
        "representation":"orthographic-wire","originalUnitsPerView":span})))
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;
    fn target(text:&str)->Value{
        json!({"text":text,"sha256":format!("{:x}",Sha256::digest(text.as_bytes())),
            "alignment":ALIGNMENT,"yaw":30})
    }
    const TETRA:&str="v -1 -1 0\nv 1 -1 0\nv 0 1 0\nv 0 0 1\nf 1 2 3\nf 1 4 2\nf 2 4 3\nf 3 4 1\n";
    #[test]
    fn owned_positions_drive_both_wire_views_and_keep_depth()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:8_000_000,..Limits::default()},&cancel);
        let field=Field{centre:[0.5,0.5],radius:0.4,delta:[0.11,0.]};
        let mut original=target(TETRA);
        let (_,a,z,r)=pose(&original,&field,0.15,&mut b)?;
        assert_ne!(a,z);
        assert_eq!(r["changedVertices"],1);
        assert_eq!(r["faces"],4);
        assert_eq!(r["depthUnchanged"],true);
        original["text"]=json!(TETRA.replace("0 0 1","0 0 2"));
        assert!(pose(&original,&field,0.15,&mut b).is_err());
        assert!(pose(&target(&TETRA.replace("0 0 1","0 0 0")),&field,0.15,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn path_bound_rejects_unseen_turnover_even_when_current_pose_is_at_rest(){
        let vertex=|x,y,w|Vertex{rest:[x,y,0.],posed:[x,y,0.],w};
        let tri=[vertex(0.,0.,0.),vertex(1.,0.,0.),vertex(0.5,0.01,1.)];
        assert!(check_face(tri,0.005).is_ok());
        assert!(check_face(tri,0.02).is_err());
    }
}

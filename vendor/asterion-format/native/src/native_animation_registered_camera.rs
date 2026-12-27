//! E04 registered opening: actual renderer projection over the exact original
//! model. Pixel targets constrain articulated motion through the true
//! perspective Jacobian; no missing depth or subsequent source-camera motion
//! is represented as independently observed.
use super::*;
type XY=[f64;2];
fn vec3(v:&Value)->Result<Vec3>{let r=rows(v)?;if r.len()!=3{return Err("E_SHAPE: registered original point".into());}Ok([finite(&r[0])?,finite(&r[1])?,finite(&r[2])?])}
fn same_projection(a:&Value,z:&Value)->Result<bool>{
    // Android JSONObject may spell a mathematically exact integer-valued
    // renderer float as "0" rather than "0.0". Compare actual binary64
    // numeric values, not the incidental JSON numeric serialization type.
    let x=a.as_object().ok_or("E_TYPE: actual opening projection")?;let y=z.as_object().ok_or("E_TYPE: retained opening projection")?;
    if x.len()!=y.len()||x.keys().any(|k|!y.contains_key(k))||a["projection"]!=z["projection"]{return Ok(false);}
    for key in ["position","target","up"]{if vec3(&a[key])?!=vec3(&z[key])?{return Ok(false);}}
    for key in ["verticalFovDegrees","near","far"]{if finite(&a[key])?!=finite(&z[key])?{return Ok(false);}}
    Ok(true)
}
fn exact_hash(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()))}
/// Match native scene_asset's binary32 glTF geometry instance bounds without
/// re-decoding any material or texture. Every original position is visited.
pub(super) fn bounds(rig:&Rig,doc:&gltf::Document,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<[Vec3;2]>{
    type Matrix32=[[f32;4];4];
    fn multiply(a:Matrix32,z:Matrix32)->Matrix32{std::array::from_fn(|c|std::array::from_fn(|r|(0..4).map(|k|a[k][r]*z[c][k]).sum()))}
    let identity:Matrix32=std::array::from_fn(|i|std::array::from_fn(|j|if i==j{1.}else{0.}));
    b.reserve((rig.locals.len()as u64).checked_mul(112).ok_or("E_LIMIT: actual opening instance transforms")?)?;
    let nodes=doc.nodes().collect::<Vec<_>>();let mut worlds=vec![identity;nodes.len()];
    let mut lo=[f32::INFINITY;3];let mut hi=[f32::NEG_INFINITY;3];
    for &i in &rig.order{b.charge(128,c)?;let node=&nodes[i];let world=multiply(rig.parents[i].map_or(identity,|p|worlds[p]),node.transform().matrix());worlds[i]=world;
        if let Some(mesh)=node.mesh(){for face in mesh.primitives(){
            let reader=face.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
            let positions=reader.read_positions().ok_or("E_SCOPE: original mesh positions for opening registration")?;
            for p in positions{b.charge(32,c)?;for r in 0..3{
                let v=world[0][r]*p[0]+world[1][r]*p[1]+world[2][r]*p[2]+world[3][r];
                if !v.is_finite(){return Err("E_NUMERIC: original opening world bound".into());}lo[r]=lo[r].min(v);hi[r]=hi[r].max(v);
            }}
        }}
    }
    if lo.iter().chain(&hi).any(|v|!v.is_finite()){return Err("E_SCOPE: actual model opening geometry extent".into());}
    Ok([lo.map(f64::from),hi.map(f64::from)])
}
pub(super) struct Projection{
    eye:Vec3,right:Vec3,up:Vec3,forward:Vec3,scale:f64,width:f64,height:f64,reference_depth:f64,
    inverse_basis:[Vec3;3],near:f64,far:f64,
}
impl Projection{
    #[cfg(test)]
    pub(super) fn terminal_fixture()->Self{
        Self{eye:[0.,0.,5.],right:[1.,0.,0.],up:[0.,1.,0.],forward:[0.,0.,-1.],
            scale:320.,width:640.,height:360.,reference_depth:5.,inverse_basis:[[1.,0.,0.],[0.,1.,0.],[0.,0.,-1.]],near:0.01,far:100.}
    }
    pub(super) fn read(record:&Value,raw:&[u8],rig:&Rig,doc:&gltf::Document,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        b.charge((raw.len()as u64).checked_mul(8).ok_or("E_LIMIT: exact registered source hash work")?,c)?;
        if record["schema"]!="e04.actual-model-opening-camera/1"||!exact_hash(&record["rasterSha256"])||
           record["guideOpeningSha256"]!=record["rasterSha256"]||record["originalSha256"]!=format!("{:x}",Sha256::digest(raw)){
            return Err("E_BINDING: exact model opening and consumed initial raster".into());
        }
        let bounds=b.with_live_scope(|b|bounds(rig,doc,bin,b,c))?;
        let source=rows(&record["modelBounds"])?;
        if source.len()!=2||[vec3(&source[0])?,vec3(&source[1])?]!=bounds{return Err("E_INTEGRITY: original native opening bounds changed".into());}
        let center=super::scale(add(bounds[0],bounds[1]),0.5);let diag=norm(sub(bounds[1],bounds[0]));
        let stage_pose: [f64;7]=serde_json::from_value(record["stagePose"].clone())?;
        let placement:[f64;7]=serde_json::from_value(record["placement"].clone())?;
        let expected=stage::StageCamera::new(stage_pose,placement,center,diag,diag)?.value()?;
        if !same_projection(&expected,&record["camera"])?{return Err("E_INTEGRITY: same actual E04 stage projection required".into());}
        let camera=crate::scene_asset::event_camera(&json!({"mode":"surface","camera":expected}),&record["canvas"])?;
        if camera.orthographic{return Err("E_TYPE: actual registered perspective source".into());}
        let eye=camera.eye;let right=camera.right;let up=camera.up;let forward=camera.forward;
        let reference_depth=dot(sub(center,eye),forward);
        let cross_axes=[cross(up,forward),cross(forward,right),cross(right,up)];let det=dot(right,cross_axes[0]);
        if !reference_depth.is_finite()||reference_depth<=camera.near||!det.is_finite()||det==0.{return Err("E_NUMERIC: actual opening projection basis".into());}
        let inverse_basis=cross_axes.map(|v|super::scale(v,1./det));
        Ok(Self{eye,right,up,forward,scale:camera.scale,width:camera.width,height:camera.height,
            reference_depth,inverse_basis,near:camera.near,far:camera.far})
    }
    fn coordinates(&self,p:Vec3)->Option<(XY,f64)>{
        let d=sub(p,self.eye);let depth=dot(d,self.forward);
        if !depth.is_finite()||depth<=self.near||depth>self.far{return None;}
        let xy=[dot(d,self.right)/depth,dot(d,self.up)/depth];
        xy.iter().all(|v|v.is_finite()).then_some((xy,depth))
    }
    pub(super) fn screen(&self,p:Vec3)->Option<XY>{let (uv,_)=self.coordinates(p)?;
        let q=[0.5+uv[0]*self.scale/self.width,0.5-uv[1]*self.scale/self.height];
        q.iter().all(|v|(0. ..=1.).contains(v)).then_some(q)}
    pub(super) fn depth_scale(&self)->f64{self.reference_depth}
    pub(super) fn ray(&self,p:XY)->Option<(crate::native_geometry::Ray,crate::native_geometry::Interval)>{
        if p.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){return None;}
        let a=(p[0]-0.5)*self.width/self.scale;let u=(0.5-p[1])*self.height/self.scale;
        let direction=add(add(super::scale(self.inverse_basis[0],a),super::scale(self.inverse_basis[1],u)),self.inverse_basis[2]);
        Some((crate::native_geometry::Ray{origin:self.eye,direction},crate::native_geometry::Interval::closed(self.near,self.far)))
    }
    pub(super) fn target(&self,p:XY)->Vec3{[(p[0]-0.5)*self.width/self.scale*self.reference_depth,(p[1]-0.5)*self.height/self.scale*self.reference_depth,0.]}
    pub(super) fn unproject_at_rest_depth(&self,point:XY,rest:Vec3)->Option<Vec3>{
        let (_,z)=self.coordinates(rest)?;let a=(point[0]-0.5)*self.width/self.scale*z;let u=(0.5-point[1])*self.height/self.scale*z;
        let p=add(self.eye,add(add(super::scale(self.inverse_basis[0],a),super::scale(self.inverse_basis[1],u)),super::scale(self.inverse_basis[2],z)));
        p.iter().all(|v|v.is_finite()).then_some(p)
    }
    /// Perspective residual/J^T r in original world units, including
    /// out-of-plane joint motion and the actual non-square viewport.
    pub(super) fn residual(&self,p:Vec3,target:Vec3)->Option<(f64,Vec3)>{
        let (uv,z)=self.coordinates(p)?;
        let actual=[uv[0]*self.reference_depth,-uv[1]*self.reference_depth];
        let r=[target[0]-actual[0],target[1]-actual[1]];
        let x=super::scale(sub(self.right,super::scale(self.forward,uv[0])),self.reference_depth/z);
        let y=super::scale(sub(super::scale(self.forward,uv[1]),self.up),self.reference_depth/z);
        let force=add(super::scale(x,r[0]),super::scale(y,r[1]));let error=r[0]*r[0]+r[1]*r[1];
        (error.is_finite()&&force.iter().all(|v|v.is_finite())).then_some((error,force))
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn perspective_jacobian_matches_numerical_residual_and_original_depth_ray(){
        let a=0.36f64;let c=a.cos();let s=a.sin();let right=[c,0.,s];let up=[0.,1.,0.];let forward=[s,0.,-c];
        let p=Projection{eye:[0.,0.,5.],right,up,forward,scale:320.,width:640.,height:360.,reference_depth:4.,inverse_basis:[right,up,forward],near:0.01,far:100.};
        let x=[0.1,0.2,0.4];let screen=p.screen(x).unwrap();let target=p.target([screen[0]+0.03,screen[1]-0.04]);
        let (e,force)=p.residual(x,target).unwrap();
        for k in 0..3{let mut point=x;point[k]+=1e-6;let plus=p.residual(point,target).unwrap().0;
            point[k]-=2e-6;let minus=p.residual(point,target).unwrap().0;assert!(((minus-plus)/2e-6-2.*force[k]).abs()<1e-6);}
        let moved=p.unproject_at_rest_depth([screen[0]+0.03,screen[1]-0.04],x).unwrap();
        assert!(p.residual(moved,target).unwrap().0<e*1e-20);
        assert!(dot(sub(moved,x),forward).abs()<1e-12);
    }
}

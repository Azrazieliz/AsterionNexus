//! Explicit model-to-stage similarity for the actual native 3D subject, not a
//! reconstruction of learned background pixels. The stage uses the existing
//! E04 right/down/depth coordinate and an authored focal plane at z=0.
use super::*;

fn unit(v:Vec3)->Result<Vec3>{let n=norm(v);if n<=0.||!n.is_finite(){return Err("E_NUMERIC: nondegenerate shared stage camera".into());}Ok(scale(v,1./n))}
fn rotate_inverse(mut v:Vec3,p:[f64;3])->Vec3{
    // Inverse of E04Surface's pitch -> yaw -> roll in its down-axis frame.
    let (s,c)=(-p[2].to_radians()).sin_cos();v=[v[0]*c-v[1]*s,v[0]*s+v[1]*c,v[2]];
    let (s,c)=(-p[1].to_radians()).sin_cos();v=[v[0]*c+v[2]*s,v[1],v[2]*c-v[0]*s];
    let (s,c)=(-p[0].to_radians()).sin_cos();v=[v[0],v[1]*c-v[2]*s,v[1]*s+v[2]*c];v
}
#[derive(Clone,Copy)]pub(super) struct StageCamera{eye:Vec3,forward:Vec3,right:Vec3,down:Vec3,scale:f64,span:f64,travel_span:f64,tangent:f64,model_center:Vec3,origin:Vec3,angles:[f64;3]}
impl StageCamera{
    pub(super) fn new(camera:[f64;7],placement:[f64;7],center:Vec3,diagonal:f64,travel_diagonal:f64)->Result<Self>{
        let [x,y,d,ax,ay,roll,fov]=camera;let [ox,oy,oz,span,pitch,yaw,bank]=placement;
        if camera.iter().chain(placement.iter()).any(|x|!x.is_finite())||d<=0.||!(0.0..180.).contains(&fov)||fov==0.||span<=0.||diagonal<=0.||!diagonal.is_finite()||!travel_diagonal.is_finite()||travel_diagonal<diagonal{return Err("E_NUMERIC: actual authored stage placement and lens".into());}
        let factor=span/diagonal;if !factor.is_finite()||factor<=0.{return Err("E_NUMERIC: actual model-to-stage similarity".into());}
        let forward=unit([ax-x,ay-y,d])?;let r=unit(cross([0.,1.,0.],forward))?;let down=cross(forward,r);let (s,c)=roll.to_radians().sin_cos();
        Ok(Self{eye:[x,y,-d],forward,right:add(scale(r,c),scale(down,s)),down:add(scale(r,-s),scale(down,c)),scale:factor,span,travel_span:travel_diagonal*factor,tangent:(fov.to_radians()*0.5).tan(),model_center:center,origin:[ox,oy,oz],angles:[pitch,yaw,bank]})
    }
    fn vector(self,stage:Vec3)->Vec3{let p=rotate_inverse(stage,self.angles);[p[0],-p[1],-p[2]]}
    fn point(self,stage:Vec3)->Vec3{add(self.model_center,scale(self.vector(sub(stage,self.origin)),1./self.scale))}
    pub(super) fn value(self)->Result<Value>{
        let eye=self.point(self.eye);let aim=add(eye,self.vector(self.forward));let up=self.vector(scale(self.down,-1.));
        let near=(1e-6/self.scale).max(f64::from(f32::MIN_POSITIVE));
        // Actual finite depth range in model units; geometry beyond the
        // known z=0 plane is subsequently checked at its measured pixels.
        let far=(norm(sub(self.eye,self.origin))+self.span*8.+self.travel_span)/self.scale;
        if eye.iter().chain(aim.iter()).chain(up.iter()).any(|v|!v.is_finite())||!far.is_finite()||far<=near{return Err("E_NUMERIC: mapped physical camera frustum".into());}
        Ok(json!({"projection":"perspective","position":eye,"target":aim,"up":up,"verticalFovDegrees":self.tangent.atan().to_degrees()*2.,"near":near,"far":far}))
    }
    pub(super) fn front_of_plane(self,x:usize,y:usize,w:usize,h:usize,depth:f32)->Result<bool>{
        if !depth.is_finite()||depth<=0.{return Err("E_EVIDENCE: coloured actual source fragment lacks metric native camera depth".into());}
        let du=((x as f64+0.5)*2./w as f64-1.)*self.tangent*w as f64/h as f64;
        let dv=((y as f64+0.5)*2./h as f64-1.)*self.tangent;
        let ray_z=self.forward[2]+self.right[2]*du+self.down[2]*dv;
        let z=self.eye[2]+f64::from(depth)*self.scale*ray_z;
        if !z.is_finite(){return Err("E_NUMERIC: actual source fragment plane depth".into());}Ok(z<=0.)
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn arbitrary_camera_and_rotated_model_preserve_authored_stage_point_and_lens()->Result<()>{
        let camera=[0.35,-0.12,1.8,-0.3,0.2,32.,68.];let model=[0.16,0.1,-0.7,0.8,32.,-44.,12.];
        let c=StageCamera::new(camera,model,[2.,3.,5.],4.,4.)?;let stage=[0.2,-0.15,-0.4];let native=c.point(stage);let eye=c.point(c.eye);
        let d=sub(native,eye);let world=sub(stage,c.eye);
        for k in [c.right,c.down,c.forward]{assert!((dot(d,c.vector(k))*c.scale-dot(world,k)).abs()<1e-12);}
        let value=c.value()?;assert!((value["verticalFovDegrees"].as_f64().unwrap()-68.).abs()<1e-12);
        let neutral=StageCamera::new([0.,0.,1.,0.,0.,0.,90.],[0.,0.,-0.5,0.65,0.,0.,0.],[0.,0.,0.],1.3,1.3)?;
        assert!(neutral.front_of_plane(3,3,7,7,1.0)?);assert!(!neutral.front_of_plane(3,3,7,7,3.0)?);Ok(())
    }
}

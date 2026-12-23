//! Aim lead follows a particular observed vertex, not a second copy of
//! its pose curve. The surface pass records each actual deformed position
//! after anchoring. Projection reopens those same binary64 observations.
use super::*;

fn exact(ok:bool)->Result<()>{
    if ok{Ok(())}else{Err("E_INTEGRITY: tracked E04 surface point no longer matches this camera window".into())}
}
fn ordinal(q:&Value)->Result<u64>{
    let v=&q["watch"];
    exact(q.get("focus").is_none()&&v.as_object().is_some_and(|o|o.len()==3))?;
    for name in ["point","source"]{
        let digest=operative::field(v,name)?;
        exact(digest.len()==64&&digest.bytes().all(|b|b.is_ascii_hexdigit()&&!b.is_ascii_uppercase()))?;
    }
    v["vertex"].as_u64().filter(|v|*v<i32::MAX as u64).ok_or_else(||"E_TYPE: tracked vertex ordinal".into())
}
fn aim(mut camera:[f64;7],world:[f64;3])->Result<[f64;7]>{
    let [x,y,z]=world;
    let [ox,oy,d,_,_,_,_]=camera;
    if !(z<=0.&&z> -d&&d>0.){return Err("E_GEOMETRY: tracked vertex must stay between the eye and backdrop".into())}
    let k=d/(d+z);
    camera[3]+=ox+k*(x-ox);
    camera[4]+=oy+k*(y-oy);
    exact(camera.iter().all(|x|x.is_finite()))?;
    Ok(camera)
}

pub(super) struct Follow{
    ordinal:u64,seen:bool,point:[f64;3],weights:Vec<u8>,world:Vec<u8>,
}
impl Follow{
    pub(super) fn open(q:&Value,triangles:&[u8],stride:usize,count:usize,first:usize,b:&mut Budget<'_>)->Result<Option<Self>>{
        let Some(input)=q["placement"].get("watch")else{
            exact(q.get("watch").is_none())?;
            return Ok(None)
        };
        let vertex=ordinal(q)?;
        exact(stride>20&&input["vertex"]==vertex&&q["watch"]["point"]==input["sha256"]&&
            q["watch"]["source"]==q["meshSha256"])?;
        let mut packed=unpack(input,stride,b)?;
        let mut point=[0.;3];
        for d in 0..3{
            point[d]=f64::from(f32::from_le_bytes(packed[d*4..d*4+4].try_into()?));
        }
        exact(point.iter().all(|x|x.is_finite()))?;
        let mut seen=if first==0{false}else{
            let prior=&q["previousSurface"]["tracking"];
            exact(prior["vertex"]==vertex)?;
            prior["seen"].as_bool().ok_or("E_TYPE: tracked vertex page continuation")?
        };
        if !seen{
            for (i,row) in triangles.chunks_exact(stride).enumerate(){
                if i%256==0{b.check()?;}
                b.charge(stride as u64,0)?;
                if row==packed.as_slice(){seen=true;break}
            }
        }
        let mut world=Vec::new();world.try_reserve_exact(product(&[count,24])?)?;
        Ok(Some(Self{ordinal:vertex,point,seen,weights:packed.split_off(20),world}))
    }
    pub(super) fn position(&mut self,shot:&mut Shot,camera:[f64;7],b:&mut Budget<'_>)->Result<()>{
        b.charge(2048,0)?;
        let skin=shot.pose.as_ref().ok_or("E_BINDING: tracking requires the prepared skin")?;
        let point=shot.point(skin.deform(self.point,&self.weights,b)?);
        let [x,y,d,ax,ay,_,_]=aim(camera,point)?;
        shot.forward=unit([ax-x,ay-y,d])?;
        shot.right=unit(cross([0.,1.,0.],shot.forward))?;
        shot.down=cross(shot.forward,shot.right);
        for v in point{self.world.extend_from_slice(&v.to_le_bytes());}
        Ok(())
    }
    pub(super) fn finish(self,q:&Value,first:usize,last:bool,b:&mut Budget<'_>)->Result<Value>{
        b.charge(self.world.len()as u64*32,0)?;
        let sha=digest(&self.world);
        if first!=0{exact(q["previousSurface"]["tracking"]["sha256"]==sha)?;}
        if last&&!self.seen{return Err("E_GEOMETRY: tracked point is absent from the rendered faces".into())}
        Ok(json!({"vertex":self.ordinal,"seen":self.seen,"sha256":sha,"data":encode(&self.world)}))
    }
}

pub(in super::super) struct Recorded(Vec<u8>);
impl Recorded{
    pub(in super::super) fn open(q:&Value,count:usize,b:&mut Budget<'_>)->Result<Option<Self>>{
        let Some(row)=q["surface"].get("tracking")else{
            exact(q.get("watch").is_none())?;
            return Ok(None)
        };
        exact(row["seen"]==true&&row["vertex"]==ordinal(q)?&&q["surface"].get("skinPose").is_some())?;
        Ok(Some(Self(unpack(row,product(&[24,count])?,b)?)))
    }
    pub(in super::super) fn adjust(&self,i:usize,camera:[f64;7],b:&mut Budget<'_>)->Result<[f64;7]>{
        b.charge(1024,0)?;
        let row=self.0.get(i*24..i*24+24).ok_or("E_SHAPE: tracked world observation")?;
        let mut world=[0.;3];
        for d in 0..3{world[d]=f64::from_le_bytes(row[d*8..d*8+8].try_into()?);}
        aim(camera,world)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn a_point_halfway_to_the_backdrop_needs_twice_the_offset(){
        let camera=[0.25,0.5,2.,0.1,-0.2,15.,45.];
        let v=aim(camera,[0.75,0.75,-1.]).unwrap();
        assert!((v[3]-1.35).abs()<1e-12&&(v[4]-0.8).abs()<1e-12);
        assert!(aim(camera,[0.,0.,-2.]).is_err());
        assert!(aim(camera,[0.,0.,0.1]).is_err());
    }
}

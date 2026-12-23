//! Torsional follow-through inside E04's existing world-space hinge.
//! A point on the fitted artwork supplies the lever. Socket acceleration
//! perturbs the angle; authored keys remain the moving equilibrium.
//! No camera-pixel motion, elapsed device time or hidden spring globals.
use super::*;
use sha2::Digest as _;
const SCHEMA:&str="e04.swing/1";

fn check(ok:bool)->Result<()>{
    if ok{Ok(())}else{Err("E_CLOCK: E04 follow-through input, carry or timing".into())}
}
fn hash(parts:&[&[u8]])->[u8;32]{
    let mut h=Sha256::new();
    for &bytes in parts{h.update(bytes);}
    h.finalize().into()
}

#[derive(Clone,Copy)]
struct State{x:f64,y:f64,vx:f64,vy:f64,angle:f64,rate:f64}
impl State{
    fn packed(self)->[u8;48]{
        let mut bytes=[0u8;48];
        for (dst,value) in bytes.chunks_exact_mut(8).zip([self.x,self.y,self.vx,self.vy,self.angle,self.rate]){
            dst.copy_from_slice(&value.to_le_bytes());
        }
        bytes
    }
    fn read(bytes:&[u8])->Result<Self>{
        check(bytes.len()==48)?;
        let mut a=[0.;6];
        for (v,row) in a.iter_mut().zip(bytes.chunks_exact(8)){*v=f64::from_le_bytes(row.try_into()?);}
        check(a.iter().all(|v|v.is_finite()))?;
        let [x,y,vx,vy,angle,rate]=a;
        Ok(Self{x,y,vx,vy,angle,rate})
    }
}

// Exact discrete state transition for a held angular spring target over
// one displayed frame. Critical damping has a finite repeated-root limit.
// No step-size-dependent simulation loop, even at a very low project FPS.
#[derive(Clone,Copy)]
struct Response{fps:f64,a:f64,b:f64,c:f64,d:f64,stop:f64}
impl Response{
    fn new(fps:f64,period_ms:f64,damping:f64,degrees:f64)->Self{
        let w=std::f64::consts::TAU*1000./period_ms;
        let k=damping*w;
        let beta=w*libm::sqrt((1.-damping)*(1.+damping));
        let dt=1./fps;
        let decay=libm::exp(-k*dt);
        let s=if beta==0.{dt}else{libm::sin(beta*dt)/beta};
        let u=libm::cos(beta*dt);
        Self{fps,a:decay*(u+k*s),b:decay*s,c:-decay*w*w*s,d:decay*(u-k*s),stop:degrees.to_radians()}
    }
    fn step(&self,previous:Option<State>,position:[f64;2],axis:[f64;2],target:f64)->Result<(State,f64,bool)>{
        let [x,y]=position;
        let [dx,dy]=axis;
        let rr=dx*dx+dy*dy;
        if !(rr.is_finite()&&rr>0.&&x.is_finite()&&y.is_finite()&&target.is_finite()){
            return Err("E_GEOMETRY: choose a finite mass point away from the fitted pivot".into())
        }
        let Some(p)=previous else{return Ok((State{x,y,vx:0.,vy:0.,angle:target,rate:0.},0.,false))};
        let vx=(x-p.x)*self.fps;let vy=(y-p.y)*self.fps;
        let sin=libm::sin(p.angle);let cos=libm::cos(p.angle);
        let rx=dx*cos-dy*sin;let ry=dx*sin+dy*cos;
        let impulse=(ry*(vx-p.vx)-rx*(vy-p.vy))/rr;
        // Shortest angular displacement: +179 to -179 is not a full spin.
        let da=p.angle-target;
        let offset=libm::atan2(libm::sin(da),libm::cos(da));
        let initial=p.rate+impulse;
        let response=self.a*offset+self.b*initial;
        let mut rate=self.c*offset+self.d*initial;
        check(vx.is_finite()&&vy.is_finite()&&response.is_finite()&&rate.is_finite())?;
        let bounded=response.clamp(-self.stop,self.stop);
        let hit=response!=bounded;
        if hit&&response.is_sign_positive()==rate.is_sign_positive(){rate=0.;}
        let angle=target+bounded;
        Ok((State{x,y,vx,vy,angle,rate},bounded.abs(),hit))
    }
}

pub(super) struct Swing{
    mass:[f64;2],model:Response,prior:Option<State>,origin:[u8;32],start:[u8;32],chain:[u8;32],
    offset:usize,cursor:usize,peak:f64,hits:usize
}
impl Swing{
    pub(super) fn read(q:&Value,row:&Value,link:&Value,b:&mut Budget<'_>)->Result<Option<Self>>{
        let Some(v)=link.get("swing")else{return Ok(None)};
        b.charge(4096,0)?;b.check()?;
        let offset=usize::try_from(pulse::integer(v,"offset",0,i32::MAX as u64)?)?;
        let fps=pulse::integer(v,"fps",1,65535)?;
        check(v["schema"]==SCHEMA&&q["offset"]==offset&&v.as_object().is_some_and(|o|o.len()==9+2*usize::from(offset!=0)))?;
        if let Some(drive)=row.get("pulse"){check(drive["fps"]==fps)?;}
        let period=pulse::integer(v,"periodMs",1,i32::MAX as u64)?;
        let damping=pulse::integer(v,"damping",0,1000)?;
        let limit=pulse::integer(v,"limit",1,180)?;
        let mass=anchor(&v["mass"])?;
        let unpack=|key:&str,n:usize|super::super::super::super::canvas::bytes(operative::field(v,key)?,n);
        let origin:[u8;32]=unpack("origin",32)?.as_slice().try_into()?;
        let start:[u8;32]=unpack("start",32)?.as_slice().try_into()?;
        let prior=if offset==0{check(origin==start)?;None}
        else{
            let bytes=unpack("state",48)?;
            let seal=hash(&[&origin,&start,&(offset as u32).to_le_bytes(),&bytes]);
            check(unpack("seal",32)?.as_slice()==seal.as_slice())?;
            Some(State::read(&bytes)?)
        };
        Ok(Some(Self{mass,model:Response::new(fps as f64,period as f64,damping as f64/1000.,limit as f64),
            prior,origin,start,chain:start,offset,cursor:offset,peak:0.,hits:0}))
    }
    pub(super) fn step(&mut self,frame:usize,socket:[f64;3],pivot:[f64;2],aspect:f64,
                       pose:&mut Transform,b:&mut Budget<'_>)->Result<()>{
        b.charge(4096,0)?;b.check()?;
        check(self.cursor==frame)?;
        let axis=[(self.mass[0]-pivot[0])*pose.scale*aspect,(self.mass[1]-pivot[1])*pose.scale];
        let target=libm::atan2(pose.sin,pose.cos);
        let (next,stretch,hit)=self.model.step(self.prior,[socket[0],socket[1]],axis,target)?;
        self.chain=hash(&[&self.chain,&(frame as u32).to_le_bytes(),&next.packed()]);
        self.peak=self.peak.max(stretch);
        self.hits+=usize::from(hit);
        self.cursor+=1;
        self.prior=Some(next);
        pose.sin=libm::sin(next.angle);
        pose.cos=libm::cos(next.angle);
        Ok(())
    }
    pub(super) fn digest(&self)->[u8;32]{self.chain}
    pub(super) fn evidence(&self)->Value{
        let Some(state)=self.prior else{return Value::Null};
        let bytes=state.packed();
        let seal=hash(&[&self.origin,&self.chain,&(self.cursor as u32).to_le_bytes(),&bytes]);
        json!({"schema":SCHEMA,"origin":encode(&self.origin),"offset":self.offset,"frames":self.cursor-self.offset,
            "start":encode(&self.start),"end":encode(&self.chain),"state":encode(&bytes),"seal":encode(&seal),
            "peakDegrees":self.peak.to_degrees(),"limitFrames":self.hits})
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn socket_acceleration_changes_the_limb_not_its_mount(){
        let model=Response::new(24.,700.,0.3,50.);
        let step=|p,x|model.step(p,[x,0.],[0.,1.],0.).unwrap();
        let rest=step(None,0.).0;
        assert_eq!(step(Some(rest),0.).1,0.);
        let moving=step(Some(rest),0.1).0;
        assert!(moving.angle>0.);
        let resumed=State::read(&moving.packed()).unwrap();
        let a=step(Some(moving),0.2).0;let b=step(Some(resumed),0.2).0;
        assert_eq!(a.packed(),b.packed());
        assert_eq!(a.x,0.2);
        assert!(step(Some(moving),100.).2);
        assert!(model.step(Some(rest),[0.;2],[0.;2],0.).is_err());
    }
    #[test]fn wrap_and_critical_damping_are_bounded(){
        let model=Response::new(30.,550.,1.,20.);
        let step=|p,degrees:f64|model.step(p,[0.;2],[1.,0.],degrees.to_radians()).unwrap();
        let first=step(None,179.).0;
        let mut value=step(Some(first),-179.);
        assert!(value.1>0.&&value.1<2.1f64.to_radians()&&!value.2);
        for _ in 0..100{value=step(Some(value.0),-179.);}
        assert!(value.1<1e-10);
    }
}

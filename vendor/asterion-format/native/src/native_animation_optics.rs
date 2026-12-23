//! Sample one optical trajectory for both E04 projection and E03 triangle
//! pages. World-space stage positions are not estimated from camera pixels.
use super::*;

#[derive(Clone,Copy)]
struct Key{frame:usize,pose:[f64;7]}
pub(super) struct Path{
    keys:Vec<Key>,ease:bool,pub(super) nearest:f64,focus:Option<joints::Target>
}

pub(in super::super) fn reserve(q:&Value)->Result<u64>{
    let mut size=0usize;
    let mut audio=pulse::count(&q["focus"])?;
    for list in [q.get("cameraKeys"),q.get("focus").and_then(|v|v.get("path"))].into_iter().flatten(){
        let count=list.as_array().ok_or("E_SHAPE: ordered camera path")?.len();
        size=size.checked_add(count).ok_or("E_LIMIT: E04 optical track")?;
    }
    if let Some(list)=q.get("focus").and_then(|v|v.get("ancestors")){
        for node in list.as_array().ok_or("E_SHAPE: E04 tracking ancestry")?{
            audio=audio.checked_add(pulse::count(node)?).ok_or("E_LIMIT: E04 cue ancestry")?;
            let count=node["path"].as_array().ok_or("E_SHAPE: ordered E04 ancestor keys")?.len();
            size=size.checked_add(count.max(1)).ok_or("E_LIMIT: E04 tracked paths")?;
        }
    }
    let total=product(&[size,4096])?.checked_add(product(&[audio,64])?).ok_or("E_LIMIT: E04 optical trajectory")?;
    Ok(u64::try_from(total)?)
}

// Weighted harmonic mean of secants. Zero derivative at a turn, endpoints
// and holds; no ringing through a subject or lens overshoot between keys.
fn velocity(left:Key,center:Key,right:Key,i:usize)->f64{
    let h=(center.frame-left.frame)as f64;
    let k=(right.frame-center.frame)as f64;
    let a=(center.pose[i]-left.pose[i])/h;
    let z=(right.pose[i]-center.pose[i])/k;
    if a==0.||z==0.||a.is_sign_negative()!=z.is_sign_negative(){return 0.}
    let w=2.*k+h;let v=k+2.*h;
    (w+v)/(w/a+v/z)
}

impl Path{
    pub(super) fn read(q:&Value,duration:usize,a:[f64;7],z:[f64;7],aspect:f64,b:&mut Budget<'_>)->Result<Self>{
        let middle=match q.get("cameraKeys"){
            Some(v)=>v.as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: interior camera keys")?.as_slice(),
            None=>&[],
        };
        if middle.len()>duration.saturating_sub(2){return Err("E_CLOCK: excess E04 camera keys".into())}
        let mut keys=Vec::new();
        keys.try_reserve_exact(middle.len()+2)?;
        keys.push(Key{frame:0,pose:a});
        let mut nearest=a[2].min(z[2]);
        for row in middle{
            b.check()?;b.charge(1024,0)?;
            let frame=positive(&row["frame"])?;
            if row.as_object().is_none_or(|v|v.len()!=2)||frame>=duration-1||
                keys.last().is_none_or(|before|frame<=before.frame){
                return Err("E_CLOCK: E04 camera keys must be ordered interior frames".into())
            }
            let values=pose(&row["pose"])?;
            nearest=nearest.min(values[2]);
            keys.push(Key{frame,pose:values});
        }
        keys.push(Key{frame:duration-1,pose:z});
        let ease=match q["interpolation"].as_str(){
            Some("linear")=>false,Some("ease")=>true,_=>return Err("E_TYPE: camera interpolation".into())
        };
        let focus=if q.get("focus").is_some(){
            Some(joints::Target::read(q,duration,nearest,aspect,b)?)
        }else{None};
        Ok(Self{keys,ease,nearest,focus})
    }
    pub(super) fn custom(&self)->bool{self.keys.len()>2||self.focus.is_some()}
    // World-space anchors need opening eye depth, never a second
    // sample of an animated target outside the current lens window.
    pub(super) fn opening(&self)->[f64;7]{self.keys[0].pose}
    fn interpolate(&self,frame:usize)->[f64;7]{
        let next=self.keys.partition_point(|k|k.frame<=frame);
        if next==self.keys.len(){return self.keys[next-1].pose}
        let a=self.keys[next-1];let z=self.keys[next];
        if frame==a.frame{return a.pose}
        let span=(z.frame-a.frame)as f64;
        let t=(frame-a.frame)as f64/span;
        if !self.ease||self.keys.len()==2{
            let f=if self.ease{t*t*(3.-2.*t)}else{t};
            return std::array::from_fn(|i|a.pose[i]*(1.-f)+z.pose[i]*f);
        }
        std::array::from_fn(|i|{
            let start=if next>=2{velocity(self.keys[next-2],a,z,i)}else{0.};
            let stop=if next+1<self.keys.len(){velocity(a,z,self.keys[next+1],i)}else{0.};
            let smooth=t*t*(3.-2.*t);
            let value=(1.-smooth)*a.pose[i]+smooth*z.pose[i]+span*t*(1.-t)*((1.-t)*start-t*stop);
            value.clamp(a.pose[i].min(z.pose[i]),a.pose[i].max(z.pose[i]))
        })
    }
    pub(super) fn verify(&self,stage:&staging::Stage)->Result<()>{
        if let Some(target)=&self.focus{target.verify(stage)?;}
        Ok(())
    }
    pub(super) fn at(&mut self,frame:usize,b:&mut Budget<'_>)->Result<[f64;7]>{
        let mut optical=self.interpolate(frame);
        if let Some(path)=&mut self.focus{
            let [x,y,z]=path.at(frame,b)?;
            // The stored aim is the intersection with the backdrop. Project
            // the moving 3D center through the eye, then add authored lead.
            let (ox,oy)=(optical[0],optical[1]);
            let factor=optical[2]/(optical[2]+z);
            optical[3]+=ox+factor*(x-ox);
            optical[4]+=oy+factor*(y-oy);
        }
        if optical.iter().any(|v|!v.is_finite())||optical[2]<=0.||optical[6]<=0.||optical[6]>=180.{
            return Err("E_GEOMETRY: non-finite E04 optical path".into())
        }
        Ok(optical)
    }
}

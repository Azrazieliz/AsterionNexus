//! Optional planar articulation inside E04. Ownership, look and timing stay
//! with the staged artwork. No invented depth, hidden body, skeletal model
//! or physical contact claim. Solve forward in world space before camera,
//! occlusion and compositing; every joint also runs while its art is hidden.
use super::*;
use std::collections::{BTreeMap,BTreeSet};
#[path="native_animation_swing.rs"]mod swing;

pub(super) fn identifier(id:&str)->Result<()>{
    if id.len()!=36||!id.bytes().enumerate().all(|(i,c)|match i{
        8|13|18|23=>c==b'-',_=>c.is_ascii_hexdigit()&&!c.is_ascii_uppercase()
    }){return Err("E_TYPE: E04 stable entity identifier".into())}
    Ok(())
}

pub(super) fn anchor(v:&Value)->Result<[f64;2]>{
    let values=v.as_array().filter(|p|p.len()==2).ok_or("E_SHAPE: E04 anchor")?;
    let uv=[finite(&values[0])?,finite(&values[1])?];
    if uv.iter().any(|x|!(0.0..=1.0).contains(x)){return Err("E_RANGE: E04 anchor outside plate".into())}
    Ok(uv)
}

pub(super) struct Link{
    pub(super) parent:String,socket:[f64;2],pivot:[f64;2],bind_height:f64,
    spring:Option<swing::Swing>,
}
impl Link{
    pub(super) fn swing(&self)->Option<Value>{self.spring.as_ref().map(swing::Swing::evidence)}
    pub(super) fn digest(&self)->Option<[u8;32]>{self.spring.as_ref().map(swing::Swing::digest)}
    pub(super) fn read(q:&Value,row:&Value,b:&mut Budget<'_>)->Result<Option<Self>>{
        let Some(j)=row.get("joint")else{return Ok(None)};
        let spring=swing::Swing::read(q,row,j,b)?;
        if j.as_object().is_none_or(|o|o.len()!=4+usize::from(spring.is_some())){return Err("E_SHAPE: E04 joint fields".into())}
        let parent=operative::field(j,"parent")?;
        identifier(parent)?;
        let bind_height=finite(&j["bindHeight"])?;
        if bind_height<=0.{return Err("E_RANGE: E04 parent bind height".into())}
        Ok(Some(Self{parent:parent.to_owned(),socket:anchor(&j["socket"])?,pivot:anchor(&j["pivot"])?,bind_height,spring}))
    }
}

#[derive(Clone,Copy)]
pub(super) struct Transform{
    pub(super) center:[f64;3],pub(super) scale:f64,pub(super) cos:f64,pub(super) sin:f64,
}
impl Transform{
    pub(super) fn from(values:[f64;6])->Self{
        let [x,y,z,scale,angle,_]=values;
        Self{center:[x,y,z],scale,cos:libm::cos(angle.to_radians()),sin:libm::sin(angle.to_radians())}
    }
    pub(super) fn offset(self,uv:[f64;2],aspect:f64)->[f64;2]{
        let x=(uv[0]-0.5)*self.scale*aspect;
        let y=(uv[1]-0.5)*self.scale;
        [x*self.cos-y*self.sin,x*self.sin+y*self.cos]
    }
    /// Child roll is local. Height follows the parent's ratio to its
    /// retained bind height, including across cuts. Independent height
    /// keys still change the child itself. Both
    /// points occupy one depth, so a moving camera cannot pry them apart.
    fn attach(&mut self,parent:Self,link:&mut Link,aspect:f64,frame:usize,b:&mut Budget<'_>)->Result<([f64;3],f64)>{
        let offset=parent.offset(link.socket,aspect);
        let socket=[parent.center[0]+offset[0],parent.center[1]+offset[1],parent.center[2]];
        let cos=self.cos*parent.cos-self.sin*parent.sin;
        let sin=self.sin*parent.cos+self.cos*parent.sin;
        let norm=libm::sqrt(cos*cos+sin*sin);
        if !norm.is_finite()||norm<=0.{return Err("E_NUMERIC: E04 hinge angle".into())}
        self.cos=cos/norm;self.sin=sin/norm;
        self.scale*=parent.scale/link.bind_height;
        if let Some(spring)=&mut link.spring{spring.step(frame,socket,link.pivot,aspect,self,b)?;}
        let pivot=self.offset(link.pivot,aspect);
        self.center=[socket[0]-pivot[0],socket[1]-pivot[1],socket[2]];
        if !self.scale.is_finite()||self.scale<=0.||self.center.iter().any(|v|!v.is_finite()){
            return Err("E_NUMERIC: E04 linked plate placement".into())
        }
        let dx=(self.center[0]+pivot[0]-socket[0]).abs();
        let dy=(self.center[1]+pivot[1]-socket[1]).abs();
        let error=dx.max(dy);
        let unit=1_f64.max(socket[0].abs()).max(socket[1].abs());
        if !error.is_finite()||error>unit*64.*f64::EPSILON{
            return Err("E_GEOMETRY: E04 hinge lost precision".into())
        }
        Ok((socket,error))
    }
}

#[derive(Default)]
pub(super) struct MotionProof{
    frames:usize,peak:f64,first:[f64;3],last:[f64;3],
}
impl MotionProof{
    pub(super) fn apply(&mut self,transform:&mut Transform,parent:Transform,link:&mut Link,aspect:f64,frame:usize,b:&mut Budget<'_>)->Result<()>{
        let (socket,error)=transform.attach(parent,link,aspect,frame,b)?;
        if self.frames==0{self.first=socket}
        self.frames+=1;
        self.peak=self.peak.max(error);
        self.last=socket;
        Ok(())
    }
    pub(super) fn record(&self,link:&Link)->Value{
        json!({"schema":"e04.planar-hinge/1","parent":link.parent,"frames":self.frames,
            "firstSocket":self.first,"lastSocket":self.last,"maximumError":self.peak})
    }
}

/// Resolve from roots to leaves. Neither depth sort nor user-specified
/// stack order establishes ancestry. Reject cycles without recursion.
pub(super) fn order(nodes:impl Iterator<Item=(String,Option<String>)>,b:&mut Budget<'_>)->Result<Vec<(usize,Option<usize>)>>{
    let rows=nodes.collect::<Vec<_>>();
    let mut ids=BTreeMap::new();
    for (i,(name,_)) in rows.iter().enumerate(){
        if ids.insert(name,i).is_some(){return Err("E_IDENTITY: repeated E04 stage member".into())}
    }
    let mut sorted=Vec::new();sorted.try_reserve_exact(rows.len())?;
    let mut children=vec![Vec::<usize>::new();rows.len()];
    for (i,(_,parent)) in rows.iter().enumerate(){
        b.charge(128,0)?;b.check()?;
        if let Some(name)=parent{
            let p=*ids.get(name).ok_or("E_IDENTITY: E04 hinge parent missing")?;
            children[p].push(i);
        }else{sorted.push((i,None))}
    }
    let mut cursor=0;
    while cursor<sorted.len(){
        let p=sorted[cursor].0;
        for &i in &children[p]{sorted.push((i,Some(p)))}
        cursor+=1;
    }
    if sorted.len()!=rows.len(){return Err("E_GEOMETRY: cyclic E04 planar rig".into())}
    Ok(sorted)
}

/// A projected E03 page doesn't carry private RGBA artwork. Bind the
/// exact ancestor paths and fitted anchor values into its camera digest;
/// rejoin each to real stage nodes when consuming the page.
pub(super) struct Target{
    nodes:Vec<(staging::Movement,Option<Link>,Option<usize>)>,aspect:f64,
}
impl Target{
    pub(super) fn read(q:&Value,duration:usize,nearest:f64,aspect:f64,b:&mut Budget<'_>)->Result<Self>{
        let focus=&q["focus"];
        let chain=match focus.get("ancestors"){
            None=>&[][..],
            Some(v)=>v.as_array().filter(|a|!a.is_empty()).ok_or("E_SHAPE: E04 tracking ancestry")?.as_slice()
        };
        let mut actual=BTreeMap::new();
        if q["mode"]=="project"{
            let layers=q["layers"].as_array().ok_or("E_IDENTITY: missing E04 tracking target")?;
            b.charge((layers.len()as u64).saturating_mul(128),0)?;
            for (index,row) in layers.iter().enumerate(){
                let id=operative::field(row,"id")?;
                if actual.insert(id,(index,row)).is_some(){return Err("E_IDENTITY: repeated E04 tracking target".into())}
            }
        }
        let mut nodes=Vec::new();nodes.try_reserve_exact(chain.len()+1)?;
        let mut used=BTreeSet::new();
        for (i,row) in std::iter::once(focus).chain(chain.iter()).enumerate(){
            let id=operative::field(row,"id")?;
            identifier(id)?;
            let joint=Link::read(q,row,b)?;
            let fields=3+usize::from(joint.is_some())+usize::from(i==0&&!chain.is_empty())+
                usize::from(row.get("pulse").is_some());
            if row.as_object().is_none_or(|o|o.len()!=fields)||!used.insert(id){
                return Err("E_TYPE: E04 tracked node".into())
            }
            let next=chain.get(i).map(|v|operative::field(v,"id")).transpose()?;
            if joint.as_ref().map(|j|j.parent.as_str())!=next{
                return Err("E_IDENTITY: missing or mismatched E04 tracking ancestry".into())
            }
            let movement=staging::Movement::read(q,row,duration,nearest,b)?;
            let index=if q["mode"]=="project"{
                let &(index,selected)=actual.get(id).ok_or("E_IDENTITY: absent tracked plate")?;
                // A two-point hold has two drivers, not a single ancestral
                // chain. Never track the parked free path as its live center.
                for field in ["path","ease","joint","pulse","hold"]{
                    if selected.get(field)!=row.get(field){return Err("E_IDENTITY: E04 tracked plate differs from stage".into())}
                }
                Some(index)
            }else{None};
            nodes.push((movement,joint,index));
        }
        Ok(Self{nodes,aspect})
    }
    pub(super) fn verify(&self,stage:&staging::Stage)->Result<()>{
        for (_,link,index) in &self.nodes{
            if let Some(expected)=link.as_ref().and_then(Link::digest){
                let i=index.ok_or("E_IDENTITY: missing hinge node")?;
                if Some(expected)!=stage.swing(i){return Err("E_CLOCK: camera and hinge follow-through disagree".into())}
            }
        }
        Ok(())
    }
    pub(super) fn at(&mut self,frame:usize,b:&mut Budget<'_>)->Result<[f64;3]>{
        let mut previous=None;
        for (motion,link,_) in self.nodes.iter_mut().rev(){
            b.check()?;b.charge(1024,0)?;
            let mut current=Transform::from(motion.at(frame)?);
            if let Some(joint)=link{
                current.attach(previous.ok_or("E_CLOCK: E04 target parent")?,joint,self.aspect,frame,b)?;
            }
            previous=Some(current);
        }
        Ok(previous.ok_or("E_IDENTITY: empty E04 target")?.center)
    }
}

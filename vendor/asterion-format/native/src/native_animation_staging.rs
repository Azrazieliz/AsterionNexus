//! Optional E04 depth tracks. Each plate is positioned independently of the
//! moving camera in the same plane coordinates as the acquired background.
//! This projects authored motion; it does not infer a rig or hidden surfaces.
use super::*;
use sha2::Digest as _;

fn rows(q:&Value)->Result<&Vec<Value>>{
    q["layers"].as_array().filter(|v|!v.is_empty()).ok_or_else(||"E_SHAPE: E04 stage tracks".into())
}
fn path(layer:&Value)->Result<&Vec<Value>>{
    layer["path"].as_array().filter(|v|!v.is_empty()).ok_or_else(||"E_SHAPE: timed E04 poses".into())
}

pub(in super::super) fn reserve(q:&Value,stride:usize)->Result<u64>{
    let items=rows(q)?;
    let mut bytes=product(&[items.len(),stride.checked_add(4096).ok_or("E_LIMIT: E04 stage extent")?])?;
    for row in items{
        bytes=bytes.checked_add(product(&[path(row)?.len(),96])?).ok_or("E_LIMIT: E04 motion keys")?;
        bytes=bytes.checked_add(product(&[pulse::count(row)?,64])?).ok_or("E_LIMIT: E04 cue frames")?;
        if row.get("hold").is_some(){
            bytes=bytes.checked_add(std::mem::size_of::<hold::Constraint>()+4096).ok_or("E_LIMIT: E04 contact record")?;
        }
    }
    Ok(u64::try_from(bytes)?)
}

#[derive(Clone,Copy)]
struct Key{at:usize,channels:[f64;6]}
pub(super) struct Movement{ease:bool,path:Vec<Key>,pulse:Option<pulse::Pulse>}
impl Movement{
    pub(super) fn read(q:&Value,row:&Value,duration:usize,nearest:f64,b:&mut Budget<'_>)->Result<Self>{
        let ease=row["ease"].as_bool().ok_or("E_TYPE: E04 path interpolation")?;
        let source=path(row)?;
        if source.len()>duration{return Err("E_CLOCK: redundant E04 object keys".into())}
        let mut keys=Vec::new();keys.try_reserve_exact(source.len())?;
        for sample in source{
            b.charge(320,0)?;b.check()?;
            let v=sample.as_array().filter(|v|v.len()==7).ok_or("E_SHAPE: E04 key frame, x y z, height, roll, opacity")?;
            let at=usize::try_from(v[0].as_u64().ok_or("E_CLOCK: E04 entity key")?)?;
            if at>=duration||keys.last().is_some_and(|k:&Key|k.at>=at){
                return Err("E_CLOCK: out-of-order E04 entity key".into())
            }
            let mut channels=[0.;6];
            for (a,field) in channels.iter_mut().zip(&v[1..]){*a=finite(field)?;}
            // The free track is parked while hinged. Its depth is not the
            // effective depth, which must come from an admitted root.
            if (row.get("joint").is_none()&&channels[2]<=-nearest)||channels[2]>0.||channels[3]<=0.||!(0.0..=1.0).contains(&channels[5]){
                return Err("E_GEOMETRY: stage must lie between eye and backdrop, with positive height and valid alpha".into())
            }
            keys.push(Key{at,channels});
        }
        if keys[0].at!=0{return Err("E_CLOCK: missing initial object pose".into())}
        Ok(Self{ease,path:keys,pulse:pulse::Pulse::read(q,row,duration,b)?})
    }
    pub(super) fn at(&self,frame:usize)->Result<[f64;6]>{
        let next=self.path.partition_point(|k|k.at<=frame);
        let a=self.path[next-1];
        let z=self.path.get(next).copied().unwrap_or(a);
        let t=if a.at==z.at{0.}else{(frame-a.at)as f64/(z.at-a.at)as f64};
        let f=if self.ease{t*t*(3.-2.*t)}else{t};
        let mut values:[f64;6]=std::array::from_fn(|i|a.channels[i]*(1.-f)+z.channels[i]*f);
        if let Some(pulse)=&self.pulse{pulse.apply(frame,&mut values)?;}
        if values.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: animated object pose".into())}
        Ok(values)
    }
}
struct Plane{
    index:usize,id:String,digest:String,art:Vec<u8>,light:bool,motion:Movement,
    pose:joints::Transform,gain:f64,joint:Option<joints::Link>,proof:joints::MotionProof,
    hold:Option<Box<hold::Constraint>>,
    sampled:u64,unblocked:u64,first:Option<usize>,last:Option<usize>,
}
impl Plane{
    fn read(q:&Value,index:usize,row:&Value,stride:usize,duration:usize,nearest:f64,b:&mut Budget<'_>)->Result<Self>{
        let id=operative::field(row,"id")?;
        joints::identifier(id)?;
        let joint=joints::Link::read(q,row,b)?;
        let light=match operative::field(row,"blend")?{
            "over"=>false,"screen"=>true,_=>return Err("E_TYPE: E04 layer compositing".into())
        };
        let motion=Movement::read(q,row,duration,nearest,b)?;
        b.charge(stride as u64*24,0)?;b.check()?;
        let art=super::super::super::canvas::bytes(operative::field(row,"rgba")?,stride)?;
        let digest=format!("{:x}",Sha256::digest(&art));
        if operative::field(row,"sha256")?!=digest{return Err("E_IDENTITY: staged plate changed".into())}
        let pose=joints::Transform::from(motion.path[0].channels);
        Ok(Self{index,id:id.to_owned(),digest,art,light,motion,joint,pose,proof:Default::default(),hold:None,
            gain:1.,sampled:0,unblocked:0,first:None,last:None})
    }

    fn advance(&mut self,frame:usize,parent:Option<joints::Transform>,aspect:f64,b:&mut Budget<'_>)->Result<()>{
        let values=self.motion.at(frame)?;
        self.pose=joints::Transform::from(values);
        self.gain=values[5];
        if let Some(link)=&mut self.joint{
            self.proof.apply(&mut self.pose,parent.ok_or("E_IDENTITY: unbound E04 hinge parent")?,link,aspect,frame,b)?;
        }
        Ok(())
    }
}

#[derive(Default)]
pub(super) struct Stage{layers:Vec<Plane>,frame:usize,chain:Vec<(usize,Option<usize>)>,depth:Vec<usize>}
impl Stage{
    pub(super) fn read(q:&Value,stride:usize,duration:usize,nearest:f64,b:&mut Budget<'_>)->Result<Self>{
        if q.get("layers").is_none(){return Ok(Self::default())}
        let items=rows(q)?;
        let mut used=std::collections::BTreeMap::new();
        let mut layers=Vec::new();layers.try_reserve_exact(items.len())?;
        for (index,row) in items.iter().enumerate(){
            let layer=Plane::read(q,index,row,stride,duration,nearest,b)?;
            if used.insert(layer.id.clone(),index).is_some(){return Err("E_IDENTITY: repeated E04 entity in a shot".into())}
            layers.push(layer);
        }
        for (i,row) in items.iter().enumerate(){
            if let Some(link)=&layers[i].joint{
                if used.get(&link.parent).is_some_and(|&p|items[p].get("hold").is_some()){
                    return Err("E_GEOMETRY: held prop cannot drive a hinge".into())
                }
            }
            if let Some(value)=row.get("hold"){
                b.check()?;b.charge(2048,0)?;
                if layers[i].joint.is_some(){return Err("E_GEOMETRY: competing E04 contact and hinge".into())}
                let constraint=hold::Constraint::read(value,duration,&used)?;
                if constraint.sources.iter().any(|&p|items[p].get("hold").is_some()){
                    return Err("E_GEOMETRY: both E04 holders must move independently of the prop".into())
                }
                layers[i].hold=Some(Box::new(constraint));
            }
        }
        let chain=if layers.iter().any(|p|p.joint.is_some()){
            joints::order(layers.iter().map(|p|(p.id.clone(),p.joint.as_ref().map(|j|j.parent.clone()))),b)?
        }else{(0..layers.len()).map(|i|(i,None)).collect()};
        let depth=(0..layers.len()).collect();
        Ok(Self{layers,frame:0,chain,depth})
    }
    pub(super) fn len(&self)->usize{self.layers.len()}
    pub(super) fn swing(&self,index:usize)->Option<[u8;32]>{
        self.layers.get(index)?.joint.as_ref()?.digest()
    }
    pub(super) fn frame(&mut self,at:usize,aspect:f64,b:&mut Budget<'_>)->Result<()>{
        if self.layers.is_empty(){return Ok(())}
        b.charge(self.layers.len()as u64*1024,0)?;
        self.frame=at;
        for &(i,ancestor) in &self.chain{
            let parent=ancestor.map(|p|self.layers[p].pose);
            if parent.is_some(){b.charge(1024,0)?;b.check()?;}
            self.layers[i].advance(at,parent,aspect,b)?;
        }
        // A held prop is a leaf. Both holders, including swinging parts of
        // the same rig, have reached their final world poses by this point.
        for i in 0..self.layers.len(){
            let Some(link)=&self.layers[i].hold else{continue};
            let peers=link.sources.map(|j|self.layers[j].pose);
            let prop=&mut self.layers[i];
            if let Some(hold)=&mut prop.hold{
                hold.apply(&mut prop.pose,peers,aspect,at,b)?;
            }
        }
        // A stable tie uses the explicit stack order (later is nearer).
        let planes=&self.layers;
        self.depth.sort_unstable_by(|&a,&z|planes[a].pose.center[2].total_cmp(&planes[z].pose.center[2]).then(z.cmp(&a)));
        Ok(())
    }
    pub(super) fn compose(&mut self,origin:[f64;3],slope:[f64;2],w:usize,h:usize,base:[u8;4],surface:Option<f64>)->([u8;4],bool){
        let aspect=w as f64/h as f64;
        let mut emission=[0.;3];
        let mut remaining=[1.;3];
        let mut trans=1.;
        let mut changed=false;
        for &index in &self.depth{
            let plane=&mut self.layers[index];
            if plane.gain==0.{continue}
            let depth=origin[2]+plane.pose.center[2];
            let dx=origin[0]+depth*slope[0]-plane.pose.center[0];
            let dy=origin[1]+depth*slope[1]-plane.pose.center[1];
            let u=(dx*plane.pose.cos+dy*plane.pose.sin)/(plane.pose.scale*aspect)+0.5;
            let v=(dy*plane.pose.cos-dx*plane.pose.sin)/plane.pose.scale+0.5;
            if !(0.0..1.0).contains(&u)||!(0.0..1.0).contains(&v){continue}
            let sx=(u*w as f64-0.5).clamp(0.,(w-1)as f64);
            let sy=(v*h as f64-0.5).clamp(0.,(h-1)as f64);
            let p=pixel(&plane.art,w,h,sx,sy);
            if p[3]==0{continue}
            plane.sampled+=1;
            if surface.is_some_and(|z|z<plane.pose.center[2]){continue}
            let alpha=plane.gain*p[3]as f64/255.;
            // Geometric attenuation, not evidence of recognition or quality.
            if remaining.iter().all(|a|*a*alpha*255. < 0.5){continue}
            changed=true;
            plane.unblocked+=1;
            if plane.first.is_none(){plane.first=Some(self.frame)}
            plane.last=Some(self.frame);
            for k in 0..3{
                let value=p[k]as f64/255.*alpha;
                emission[k]+=remaining[k]*value;
                remaining[k]*=1.-(if plane.light{value}else{alpha});
            }
            trans*=1.-alpha;
        }
        if !changed{return (base,true)}
        let back=base[3]as f64/255.;
        let alpha=1.-trans*(1.-back);
        let mut result=[0;4];
        if alpha>0.{
            for k in 0..3{
                result[k]=((emission[k]*255.+remaining[k]*base[k]as f64*back)/alpha).round().clamp(0.,255.)as u8;
            }
            result[3]=(alpha*255.).round().clamp(0.,255.)as u8;
        }
        (result,remaining.iter().any(|a|*a*255. >= 0.5))
    }
    pub(super) fn evidence(self)->Value{
        Value::Array(self.layers.into_iter().enumerate().map(|(i,v)|{
            debug_assert_eq!(i,v.index);
            let mut result=json!({"id":v.id,"sha256":v.digest,"sampled":v.sampled,
                "unblocked":v.unblocked,"first":v.first,"last":v.last});
            if let Some(link)=&v.joint{
                result["joint"]=v.proof.record(link);
                if let Some(record)=link.swing(){result["swing"]=record;}
            }
            if let Some(hold)=v.hold{result["hold"]=hold.evidence()}
            if let Some(pulse)=v.motion.pulse{result["pulse"]=pulse.evidence()}
            result
        }).collect())
    }
}

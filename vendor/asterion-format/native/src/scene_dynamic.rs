//! glTF-owned articulation, morphs and animation evaluation. The bind state is
//! immutable; time selection produces disposable geometry for the exact frame.
use super::*;
use crate::owned_mechanics::interval::Range as DirectedArc;
#[path="scene_dynamic_world_sweep.rs"]pub(super) mod world_sweep;
#[path="scene_coordinate.rs"]mod coordinate;

type MorphDeltas=(Option<Vec<V3>>,Option<Vec<V3>>,Option<Vec<V3>>);
#[derive(Clone,Default)]
pub(super) struct Deformation{
    influences:Vec<(Vec<[u16;4]>,Vec<[f32;4]>)>,
    morphs:Vec<MorphDeltas>,
}
impl Deformation{
    pub(super) fn has_skin(&self)->bool{!self.influences.is_empty()}
    pub(super) fn resident_bytes(&self)->Result<u64>{let mut retained=RetainedScene(std::mem::size_of::<Self>()as u64);
        retained.vec(&self.influences)?;for(joints,weights)in &self.influences{retained.vec(joints)?;retained.vec(weights)?;}
        retained.vec(&self.morphs)?;for(positions,normals,tangents)in &self.morphs{for values in [positions,normals,tangents].into_iter().flatten(){retained.vec(values)?;}}
        Ok(retained.0)
    }
    pub fn bytes(&self)->usize{
        let roster=self.morphs.len().saturating_mul(std::mem::size_of::<MorphDeltas>());
        self.influences.iter().map(|(j,w)|j.len()*8+w.len()*16).sum::<usize>()
            .saturating_add(roster)
            .saturating_add(self.morphs.iter().map(|(p,n,t)|p.as_ref().map_or(0,|v|v.len()*12)+n.as_ref().map_or(0,|v|v.len()*12)+t.as_ref().map_or(0,|v|v.len()*12)).sum::<usize>())
    }
}
pub(super) fn deformation(p:&gltf::Primitive,blob:&[u8],count:usize,limit:usize,c:&AtomicBool)->Result<Deformation>{
    let mut result=Deformation::default();let reader=p.reader(|buffer|if buffer.index()==0{Some(blob)}else{None});
    let mut sets=BTreeSet::new();let mut bytes=0usize;
    for (semantic,a) in p.attributes(){if let gltf::Semantic::Joints(set)|gltf::Semantic::Weights(set)=semantic{
        if a.count()!=count{return Err("E_LIMIT: skin influence extent".into());}sets.insert(set);
    }}
    for set in sets{
        check(c)?;bytes=bytes.checked_add(count.checked_mul(24).ok_or("E_LIMIT: skin bytes")?).filter(|n|*n<=limit).ok_or("E_LIMIT: skin bytes")?;
        let joints=reader.read_joints(set).ok_or("E_INTEGRITY: missing joint influence set")?.into_u16().collect::<Vec<_>>();
        let weights=reader.read_weights(set).ok_or("E_INTEGRITY: missing joint weight set")?.into_f32().collect::<Vec<_>>();
        if joints.len()!=count||weights.len()!=count||weights.iter().flatten().any(|w|!w.is_finite()||*w<0.){return Err("E_INTEGRITY: skin influence values".into());}
        result.influences.push((joints,weights));
    }
    if !result.influences.is_empty(){for i in 0..count{if i%4096==0{check(c)?;}
        let sum=result.influences.iter().flat_map(|(_,w)|w[i]).sum::<f32>();
        if !sum.is_finite()||(sum-1.).abs()>0.01{return Err("E_INTEGRITY: skin weights do not sum to one".into());}
    }}
    // Every actual coefficient and roster entry consumes admitted
    // resident bytes; a fixed target count is not a GLB format limit.
    let morph_count=p.morph_targets().len();
    bytes=bytes.checked_add(morph_count.checked_mul(std::mem::size_of::<MorphDeltas>()).ok_or("E_LIMIT: morph roster bytes")?)
        .filter(|n|*n<=limit).ok_or("E_LIMIT: morph roster bytes")?;
    result.morphs.try_reserve_exact(morph_count)?;
    for target in p.morph_targets(){check(c)?;
        for accessor in [target.positions(),target.normals(),target.tangents()].into_iter().flatten(){
            if accessor.count()!=count{return Err("E_INTEGRITY: morph target extent".into());}
            bytes=bytes.checked_add(count.checked_mul(12).ok_or("E_LIMIT: morph bytes")?).filter(|n|*n<=limit).ok_or("E_LIMIT: morph bytes")?;
        }
    }
    for (p,n,t) in reader.read_morph_targets(){
        check(c)?;let p=p.map(|v|v.collect::<Vec<_>>());let n=n.map(|v|v.collect::<Vec<_>>());let t=t.map(|v|v.collect::<Vec<_>>());
        for values in [&p,&n,&t].into_iter().flatten(){if values.len()!=count||values.iter().flatten().any(|n|!n.is_finite()){return Err("E_INTEGRITY: morph target values".into());}}
        result.morphs.push((p,n,t));
    }Ok(result)
}

pub(super) fn native_deformation(value:&Value,count:usize,limit:usize,c:&AtomicBool)->Result<Deformation>{
    let mut result=Deformation::default();let mut bytes=0usize;
    if value["space"]=="world"&&value["deformation"]=="final"{
        for field in ["weights","joint_indices"]{if value.get(field).is_some_and(|v|!v.is_null()&&v.as_array().is_none_or(|a|!a.is_empty())){
            return Err("E_CONFLICT: final world geometry also declares unapplied skin influences".into());}}
        // The original skin/morph channels remain in sourcePrimitive and the
        // independent originalGeometry closure. This selected representation
        // already contains their actual world result and must not apply twice.
        return Ok(result);
    }
    if value.get("weights").is_some()||value.get("joint_indices").is_some(){
        for key in ["weights","joint_indices"]{if value[key].as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: native skin attribute extent".into());}}
        let weights=value["weights"].as_array().ok_or("E_SHAPE: native joint weights")?;
        let joints=value["joint_indices"].as_array().ok_or("E_SHAPE: native joint indices")?;
        let mut widest=0usize;
        // Native sparse rows remain complete. The four-wide representation is
        // only an internal SIMD/interchange grouping, never a top-k selection.
        for(index,(weights,joints))in weights.iter().zip(joints).enumerate(){if index%1024==0{check(c)?;}
            let weights=weights.as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: positive-length native influence row")?;
            let joints=joints.as_array().filter(|v|v.len()==weights.len()).ok_or("E_SHAPE: aligned native joint and weight row")?;
            widest=widest.max(weights.len());let mut total=0f64;let mut represented=0f64;
            for(slot,(weight,joint))in weights.iter().zip(joints).enumerate(){if slot%4096==0{check(c)?;}
                let weight=weight.as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.).ok_or("E_TYPE: finite nonnegative native joint weight")?;
                u16::try_from(joint.as_u64().ok_or("E_TYPE: native joint index")?)?;total+=weight;represented+=f64::from(weight as f32);
            }
            if (total-1.).abs()>1e-5||(represented-1.).abs()>1e-5{return Err("E_INTEGRITY: normalized complete native joint weights".into());}
        }
        let sets=widest.div_ceil(4);bytes=sets.checked_mul(count.checked_mul(24).and_then(|n|n.checked_add(192)).ok_or("E_LIMIT: native influence set extent")?)
            .filter(|n|*n<=limit).ok_or("E_LIMIT: native complete skin allocation")?;
        result.influences=Vec::with_capacity(sets);for _ in 0..sets{check(c)?;result.influences.push((vec![[0u16;4];count],vec![[0f32;4];count]));}
        for(index,(weights,joints))in weights.iter().zip(joints).enumerate(){if index%1024==0{check(c)?;}
            for(slot,(weight,joint))in weights.as_array().ok_or("E_SHAPE: native influence weights")?.iter().zip(joints.as_array().ok_or("E_SHAPE: native joint indices")?).enumerate(){
                if slot%4096==0{check(c)?;}let set=&mut result.influences[slot/4];set.0[index][slot%4]=u16::try_from(joint.as_u64().ok_or("E_TYPE: native joint index")?)?;
                set.1[index][slot%4]=weight.as_f64().ok_or("E_TYPE: native joint weight")?as f32;
            }
        }
    }
    if let Some(targets)=value["morphTargets"].as_array().or_else(||value["morph_targets"].as_array()){
        bytes=bytes.checked_add(targets.len().checked_mul(std::mem::size_of::<MorphDeltas>()).ok_or("E_LIMIT: native morph roster bytes")?)
            .filter(|n|*n<=limit).ok_or("E_LIMIT: native morph roster bytes")?;
        result.morphs.try_reserve_exact(targets.len())?;
        for target in targets{check(c)?;
            let mut arrays=Vec::with_capacity(3);
            for key in ["positions","normals","tangents"]{
                if let Some(v)=target.get(key){if v.as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: native morph target extent".into());}
                    if key!="positions"&&value.get(key).is_none(){return Err("E_INTEGRITY: native morph target lacks its base attribute".into());}
                    bytes=bytes.checked_add(count.checked_mul(12).ok_or("E_LIMIT: native morph bytes")?).filter(|n|*n<=limit).ok_or("E_LIMIT: native morph bytes")?;
                    arrays.push(Some(native::floats::<3>(v,c)?));
                }else{arrays.push(None);}
            }
            result.morphs.push((arrays.remove(0),arrays.remove(0),arrays.remove(0)));
        }
    }Ok(result)
}

#[derive(Clone)]
struct Node{
    matrix:Option<M4>,translation:V3,rotation:[f32;4],scale:V3,weights:Vec<f32>,skin:Option<usize>,parent:Option<usize>,
}
#[derive(Clone)]
struct Skin{joints:Vec<usize>,inverse:Vec<M4>}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Property{Translation,Rotation,Scale,Weights}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Interpolation{Step,Linear,Cubic}
#[derive(Clone)]
struct Channel{node:usize,property:Property,interpolation:Interpolation,times:Vec<f64>,values:Vec<f32>,components:usize}
#[derive(Clone)]
struct SurfaceTrack{
    node:usize,primitive:usize,times:Vec<f64>,positions:Vec<Vec<V3>>,interpolation:Interpolation,
    velocities:Vec<Vec<V3>>,outgoing:Vec<Option<Vec<V3>>>,
}
impl SurfaceTrack{
    fn sample(&self,lower:usize,upper:usize,u:f64,span:f64,index:usize)->V3{
        let a=self.positions[lower][index];let z=self.positions[upper][index];
        if self.interpolation==Interpolation::Step||lower==upper{return a;}
        if self.interpolation==Interpolation::Linear{
            return std::array::from_fn(|k|((1.-u)*f64::from(a[k])+u*f64::from(z[k]))as f32);
        }
        let outgoing=self.outgoing.get(lower).and_then(Option::as_ref).unwrap_or(&self.velocities[lower])[index];
        let incoming=self.velocities[upper][index];
        let square=u*u;let cube=square*u;
        let h=[2.*cube-3.*square+1.,cube-2.*square+u,-2.*cube+3.*square,cube-square];
        std::array::from_fn(|k|(h[0]*f64::from(a[k])+h[1]*span*f64::from(outgoing[k])+
            h[2]*f64::from(z[k])+h[3]*span*f64::from(incoming[k]))as f32)
    }
}
#[derive(Clone)]
struct Animation{name:String,channels:Vec<Channel>,surfaces:Vec<SurfaceTrack>,coordinate:Option<coordinate::Track>,
    material:Option<material_timeline::Track>,portable_material:Option<portable_material::Tracks>,start:f64,end:f64,clock:Option<Value>}
pub(super) struct Rig{nodes:Vec<Node>,order:Vec<usize>,skins:Vec<Skin>,animations:Vec<Animation>,bytes:usize}

fn native_timeline(value:&Value,scene:&Value,parts:&[&Value],instances:&[Instance],materials:&[Material],owns_view_motion:bool,native_joints:&[Value],names:&BTreeMap<&str,usize>,joint_start:usize,nodes:&[Node],bytes:&mut usize,limit:usize,c:&AtomicBool,admit:&dyn Fn(u64)->Result<()>)->Result<Animation>{
    fn reserve(bytes:&mut usize,n:usize,limit:usize)->Result<()>{
        *bytes=bytes.checked_add(n).filter(|n|*n<=limit).ok_or("E_LIMIT: retained timeline memory")?;Ok(())
    }
    fn seconds(value:&Value)->Result<f64>{
        let numerator=value["numerator"].as_u64().ok_or("E_CLOCK: nonnegative exact timeline numerator")?;
        let denominator=value["denominator"].as_u64().filter(|n|*n!=0).ok_or("E_CLOCK: positive exact timeline denominator")?;
        let seconds=numerator as f64/denominator as f64;
        if !seconds.is_finite()||seconds>1e12{return Err("E_CLOCK: timeline display range".into());}Ok(seconds)
    }
    fn clock(value:&Value,bytes:&mut usize,limit:usize,c:&AtomicBool,admit:&dyn Fn(u64)->Result<()>)->Result<Vec<f64>>{
        let values=value.as_array().filter(|v|!v.is_empty()).ok_or("E_CLOCK: explicit retained timeline times")?;
        if values.len()>10_000_000{return Err("E_LIMIT: retained timeline keys".into());}
        reserve(bytes,values.len().checked_mul(8).ok_or("E_LIMIT: timeline clock bytes")?,limit)?;
        let mut times=Vec::new();times.try_reserve_exact(values.len())?;
        for(index,value)in values.iter().enumerate(){if index%4096==0{check(c)?;}admit(16)?;let time=seconds(value)?;
            if times.last().is_some_and(|last|*last>=time){return Err("E_CLOCK: distinct increasing timeline times must remain distinguishable for display".into());}times.push(time);
        }Ok(times)
    }
    fn interpolation(value:&Value)->Result<Interpolation>{match value.as_str().unwrap_or("LINEAR"){
        "STEP"=>Ok(Interpolation::Step),"LINEAR"=>Ok(Interpolation::Linear),"CUBICSPLINE"=>Ok(Interpolation::Cubic),_=>Err("E_CAPABILITY: retained timeline interpolation".into())}}
    if value["units"]["position"]!="m"||value["units"]["time"]!="s"||value["units"]["rotation"]!="unit-quaternion-xyzw"{
        return Err("E_UNITS: retained timeline must declare metres, seconds and unit xyzw rotations".into());
    }
    let times=clock(&value["times"],bytes,limit,c,admit)?;admit(16)?;let end=seconds(&value["duration"])?;
    if times[0]!=0.||*times.last().ok_or("E_CLOCK: no retained timeline samples")?>end{return Err("E_CLOCK: retained timeline origin or duration".into());}
    let rows=value.get("channels").map(|v|v.as_array().map(Vec::as_slice).ok_or("E_TYPE: retained timeline channels")).transpose()?.unwrap_or(&[]);
    let cloth=value.get("cloth").map(|v|v.as_array().map(Vec::as_slice).ok_or("E_TYPE: retained timeline cloth tracks")).transpose()?.unwrap_or(&[]);
    if rows.len()>65536||cloth.len()>instances.len(){return Err("E_LIMIT: retained timeline channels".into());}
    reserve(bytes,rows.len().checked_mul(192).and_then(|n|n.checked_add(cloth.len().checked_mul(160)?)).ok_or("E_LIMIT: timeline metadata")?,limit)?;
    let mut channels=Vec::with_capacity(rows.len());let mut used=BTreeSet::new();
    for row in rows{
        check(c)?;admit(128)?;
        let id=row["target"]["id"].as_str().ok_or("E_IDENTITY: retained channel target")?;
        let (node,property,components)=match row["target"]["kind"].as_str(){
            Some("joint")=>{
                let node=joint_start+*names.get(id).ok_or("E_SCOPE: retained channel owns no such joint")?;
                let property=match row["path"].as_str(){Some("rotation")=>Property::Rotation,Some("translation")=>Property::Translation,Some("scale")=>Property::Scale,_=>return Err("E_CAPABILITY: retained joint property".into())};
                (node,property,if property==Property::Rotation{4}else{3})
            },
            Some("component") if super::component_pose::direct_channel(row)=>{
                if parts.len()!=instances.len(){return Err("E_BINDING: native direct object component incidence".into());}
                admit(u64::try_from(parts.len())?.checked_mul(32).ok_or("E_LIMIT: actual direct object track lookup")?)?;
                let mut selected=None;
                for (part,instance) in parts.iter().zip(instances){
                    if part["id"]!=id{continue;}
                    let n=instance.node;
                    let receiver=nodes.get(n).ok_or("E_SCOPE: actual direct animated object node")?;
                    if receiver.matrix.is_some()||receiver.skin.is_some()||!instance.geometry.deformation.influences.is_empty(){
                        return Err("E_CONFLICT: direct unskinned object motion cannot override a retained matrix or joint skin".into());
                    }
                    if selected.replace(n).is_some_and(|prior|prior!=n){return Err("E_CONFLICT: ambiguous actual direct object node".into());}
                }
                let node=selected.ok_or("E_SCOPE: actual direct object motion has no retained node")?;
                let property=match row["path"].as_str(){
                    Some("translation")=>Property::Translation,Some("rotation")=>Property::Rotation,Some("scale")=>Property::Scale,
                    _=>return Err("E_SCOPE: actual component transform property".into()),
                };
                (node,property,if property==Property::Rotation{4}else{3})
            },
            Some("component") if row["path"]=="weights"=>{
                if parts.len()!=instances.len(){return Err("E_BINDING: native morph component incidence".into());}
                admit(u64::try_from(parts.len())?.checked_mul(32).ok_or("E_LIMIT: actual morph channel binding work")?)?;
                let mut selected=None;
                for (part,instance) in parts.iter().zip(instances){
                    if part["id"]!=id{continue;}
                    let n=instance.node;
                    let width=nodes.get(n).ok_or("E_SCOPE: retained morph node")?.weights.len();
                    if width==0||instance.geometry.deformation.morphs.len()!=width{
                        return Err("E_BINDING: actual native morph target extent".into());
                    }
                    if selected.is_some_and(|p|p!=(n,width)){return Err("E_CONFLICT: ambiguous retained morph component".into());}
                    selected=Some((n,width));
                }
                let(n,width)=selected.ok_or("E_SCOPE: retained channel owns no such morph component")?;
                (n,Property::Weights,width)
            },
            _=>return Err("E_CAPABILITY: retained channel target kind/property".into()),
        };
        if node>=nodes.len(){return Err("E_SCOPE: retained channel node".into());}
        let observed_root=row["nativeBinding"]=="observed-root-joint-skin";
        let observed_chain=row["nativeBinding"]=="observed-stationary-joint-skin";
        let observed_relative=row["nativeBinding"]=="observed-relative-joint-skin";
        let observed_orientation=row["nativeBinding"]=="observed-local-orientation-skin";
        if (observed_root||observed_chain||observed_relative||observed_orientation)
            &&(node<joint_start||property!=Property::Rotation||
                !observed_orientation&&nodes[node].parent.is_none()!=observed_root||row["interpolation"]!="LINEAR"){
            return Err("E_SCOPE: an observed finite hinge must rotate its actual scoped skinned joint".into());
        }
        if !used.insert((node,property as u8)){return Err("E_CONFLICT: repeated retained animation property".into());}
        let interpolation=interpolation(&row["interpolation"])?;
        let channel_times=if let Some(own)=row.get("times"){
            if row["clock"]["timeUnit"]!="s"||row["clock"]["encoding"]!="rational"{return Err("E_CLOCK: overriding channel times requires an explicit rational second clock".into());}
            clock(own,bytes,limit,c,admit)?
        }else{reserve(bytes,times.len().checked_mul(8).ok_or("E_LIMIT: timeline clock copy")?,limit)?;admit(times.len()as u64)?;times.clone()};
        if channel_times.last().is_none_or(|t|*t>end){return Err("E_CLOCK: channel beyond timeline duration".into());}
        let samples=row["samples"].as_array().filter(|v|v.len()==channel_times.len()).ok_or("E_SHAPE: retained channel sample extent")?;
        let multiplicity=if interpolation==Interpolation::Cubic{3}else{1};
        let scalars=samples.len().checked_mul(components).and_then(|n|n.checked_mul(multiplicity)).ok_or("E_LIMIT: retained channel scalars")?;
        reserve(bytes,scalars.checked_mul(4).ok_or("E_LIMIT: retained channel bytes")?,limit)?;
        let mut values=Vec::with_capacity(scalars);
        for(index,sample)in samples.iter().enumerate(){if index%4096==0{check(c)?;}
            let vectors=if interpolation==Interpolation::Cubic{
                sample.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: cubic in tangent, value, out tangent")?.as_slice()
            }else{std::slice::from_ref(sample)};
            for(slot,vector)in vectors.iter().enumerate(){
                admit((components as u64).checked_mul(32).ok_or("E_LIMIT: actual retained channel scalar work")?)?;
                let vector=vector.as_array().filter(|v|v.len()==components).ok_or("E_SHAPE: retained channel vector")?;
                let offset=values.len();for scalar in vector{values.push(scalar.as_f64().filter(|v|v.is_finite()&&v.abs()<=f32::MAX as f64).ok_or("E_TYPE: finite retained channel scalar")?as f32);}
                if property==Property::Rotation&&(interpolation!=Interpolation::Cubic||slot==1){
                    let squared=values[offset..].iter().map(|v|(*v as f64)*(*v as f64)).sum::<f64>();
                    if (squared-1.).abs()>1e-4{return Err("E_INTEGRITY: retained rotation samples must be unit quaternions".into());}
                }
            }
        }
        if node<joint_start&&property==Property::Scale{
            super::component_pose::admit_scale(&channel_times,&values,row["interpolation"].as_str().unwrap_or("LINEAR"),admit)?;
        }
        channels.push(Channel{node,property,interpolation,times:channel_times,values,components});
    }
    let mut surfaces=Vec::with_capacity(cloth.len());let mut surface_ids=BTreeSet::new();
    for row in cloth{
        check(c)?;admit((parts.len()as u64).checked_mul(16).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: cloth binding work")?)?;if row["space"]!="world"||row["deformation"]!="final"{return Err("E_CAPABILITY: retained cloth requires final world-space samples".into());}
        let id=row["component"].as_str().ok_or("E_IDENTITY: retained cloth component")?;
        let mut matching=parts.iter().enumerate().filter(|(_,part)|part["id"]==id);
        let(index,_)=matching.next().ok_or("E_SCOPE: retained cloth component")?;
        if matching.next().is_some(){return Err("E_CONFLICT: ambiguous retained cloth component identity".into());}
        let instance=instances.get(index).ok_or("E_SCOPE: retained cloth instance")?;
        if !surface_ids.insert((instance.node,instance.primitive)){return Err("E_CONFLICT: repeated retained cloth component".into());}
        if row.get("times").is_some(){return Err("E_CLOCK: final cloth samples use the declared timeline clock".into());}
        let interpolation=interpolation(&row["interpolation"])?;
        if interpolation!=Interpolation::Cubic&&(row.get("velocities").is_some()||row.get("outgoingVelocities").is_some()){
            return Err("E_SCOPE: surface derivative records require an explicit native cubic clock".into());
        }
        let frames=row["positions"].as_array().filter(|v|v.len()==times.len()).ok_or("E_SHAPE: retained cloth frame extent")?;
        let count=instance.geometry.positions.len();
        let extent=frames.len().checked_mul(count.checked_mul(12).and_then(|n|n.checked_add(32)).ok_or("E_LIMIT: cloth frame bytes")?).and_then(|n|n.checked_add(times.len().checked_mul(8)?)).ok_or("E_LIMIT: retained cloth bytes")?;
        reserve(bytes,extent,limit)?;let mut positions=Vec::with_capacity(frames.len());
        for frame in frames{
            if frame.as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: retained cloth topology extent".into());}
            admit((count as u64).checked_mul(96).ok_or("E_LIMIT: cloth frame work")?)?;
            positions.push(native::floats::<3>(frame,c)?);
        }
        let mut velocities=Vec::new();let mut outgoing=Vec::new();
        if interpolation==Interpolation::Cubic{
            let rates=row["velocities"].as_array().filter(|v|v.len()==times.len())
                .ok_or("E_SHAPE: every original cubic surface key needs the full world rate field")?;
            let frame_bytes=count.checked_mul(12).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: actual surface tangent extent")?;
            reserve(bytes,rates.len().checked_mul(frame_bytes).ok_or("E_LIMIT: all actual surface tangents")?,limit)?;
            velocities.try_reserve_exact(rates.len())?;
            for field in rates{
                if field.as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: native surface rate vertex incidence".into());}
                admit(u64::try_from(frame_bytes)?.checked_mul(8).ok_or("E_LIMIT: actual tangent parsing work")?)?;
                velocities.push(native::floats::<3>(field,c)?);
            }
            if let Some(after)=row.get("outgoingVelocities"){
                let after=after.as_array().filter(|v|v.len()==times.len()).ok_or("E_SHAPE: full optional outgoing surface clock")?;
                reserve(bytes,after.len().checked_mul(48).ok_or("E_LIMIT: retained outgoing surface rate incidence")?,limit)?;
                outgoing.try_reserve_exact(after.len())?;
                for field in after{
                    admit(16)?;
                    if field.is_null(){outgoing.push(None);continue;}
                    if field.as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: outgoing native surface rate vertex incidence".into());}
                    reserve(bytes,frame_bytes,limit)?;
                    admit(u64::try_from(frame_bytes)?.checked_mul(8).ok_or("E_LIMIT: actual outgoing rate parsing work")?)?;
                    outgoing.push(Some(native::floats::<3>(field,c)?));
                }
            }
        }
        admit(times.len()as u64)?;
        surfaces.push(SurfaceTrack{node:instance.node,primitive:instance.primitive,times:times.clone(),positions,interpolation,
            velocities,outgoing});
    }
    let coordinate=value.get("coordinatePath").filter(|source|!source.is_null()).map(|source|coordinate::Track::load(source,&times,&value["times"],parts,instances,native_joints,names,joint_start,nodes,bytes,limit,c,admit)).transpose()?;
    if let Some(track)=&coordinate{
        for(node,property)in track.joint_properties(){admit(32)?;if used.contains(&(node,property as u8)){return Err("E_CONFLICT: actual coordinate path and keyframe channel both own the same joint property".into());}}
        for(node,primitive)in &surface_ids{admit(32)?;if track.surface(*node,*primitive).is_some(){return Err("E_CONFLICT: actual coordinate path and sampled cloth both own the same surface".into());}}
    }
    let mut hierarchy_nodes=Vec::new();
    if super::component_pose::Hierarchy::requested(parts){
        reserve(bytes,joint_start,limit)?;
        hierarchy_nodes.try_reserve_exact(joint_start)?;hierarchy_nodes.resize(joint_start,false);
        for (index,node) in nodes.iter().take(joint_start).enumerate(){
            admit(16)?;
            if let Some(parent)=node.parent{
                if parent>=joint_start{return Err("E_CONFLICT: explicit ordinary object hierarchy cannot bind a skeleton node".into());}
                hierarchy_nodes[index]=true;hierarchy_nodes[parent]=true;
            }
        }
    }
    for instance in instances{
        admit(48)?;
        let n=instance.node;
        if surface_ids.contains(&(n,instance.primitive))||coordinate.as_ref().is_some_and(|track|track.surface(n,instance.primitive).is_some()){
            if hierarchy_nodes.get(n)==Some(&true){
                return Err("E_CONFLICT: final world geometry cannot carry or follow an explicit ordinary object hierarchy".into());
            }
            if [Property::Translation,Property::Rotation,Property::Scale].into_iter().any(|kind|used.contains(&(n,kind as u8))){
                return Err("E_CONFLICT: final world geometry and direct component TRS both own the same animated object".into());
            }
        }
    }
    *bytes-=hierarchy_nodes.len();
    drop(hierarchy_nodes);
    let material=value.get("materialChannels").filter(|row|!row.is_null()).map(|row|
        material_timeline::Track::load(row,&times,&value["times"],&value["duration"],end,scene,parts,instances,materials,bytes,limit,admit)).transpose()?;
    if channels.is_empty()&&surfaces.is_empty()&&coordinate.is_none()&&material.is_none()&&!owns_view_motion{
        return Err("E_INCOMPLETE: retained timeline has no owned geometry, materials or actual production optics".into());
    }
    let clock_bytes=crate::native_program::value_bytes(&value["times"],limit.saturating_sub(*bytes)as u64,0)?
        .checked_add(crate::native_program::value_bytes(&value["duration"],limit.saturating_sub(*bytes)as u64,0)?).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: retained exact clock metadata")?;
    reserve(bytes,usize::try_from(clock_bytes)?,limit)?;admit(clock_bytes.div_ceil(16))?;
    let name=value["name"].as_str().unwrap_or("Native animation");reserve(bytes,name.len(),limit)?;
    Ok(Animation{name:name.into(),channels,surfaces,coordinate,material,portable_material:None,start:0.,end,clock:Some(json!({"times":value["times"],"duration":value["duration"],"units":"s","encoding":"rational"}))})
}
impl Rig{
    pub(super) fn samples_material(&self,view:&NativeView)->bool{
        view.animation.and_then(|i|self.animations.get(i)).is_some_and(|clip|
            clip.material.is_some()||clip.portable_material.as_ref().is_some_and(|track|track.len()>0))
    }
    pub(super) fn resident_bytes(&self)->Result<u64>{let mut retained=RetainedScene(std::mem::size_of::<Self>()as u64);
        retained.vec(&self.nodes)?;for node in &self.nodes{retained.vec(&node.weights)?;}retained.vec(&self.order)?;
        retained.vec(&self.skins)?;for skin in &self.skins{retained.vec(&skin.joints)?;retained.vec(&skin.inverse)?;}
        retained.vec(&self.animations)?;for animation in &self.animations{retained.text(&animation.name)?;retained.vec(&animation.channels)?;
            if let Some(track)=&animation.portable_material{track.resident(&mut retained)?;}
            for channel in &animation.channels{retained.vec(&channel.times)?;retained.vec(&channel.values)?;}
            retained.vec(&animation.surfaces)?;for surface in &animation.surfaces{retained.vec(&surface.times)?;retained.vec(&surface.positions)?;
                for frame in &surface.positions{retained.vec(frame)?;}
                retained.vec(&surface.velocities)?;for rate in &surface.velocities{retained.vec(rate)?;}
                retained.vec(&surface.outgoing)?;for rate in surface.outgoing.iter().flatten(){retained.vec(rate)?;}}
            if let Some(track)=&animation.coordinate{track.resident(&mut retained)?;}
            if let Some(track)=&animation.material{track.resident(&mut retained)?;}
            if let Some(clock)=&animation.clock{retained.value(clock)?;}}
        Ok(retained.0)
    }
    pub fn native(value:&Value,parts:&[&Value],instances:&[Instance],materials:&[Material],budget:&RenderBudget,limit:usize,c:&AtomicBool,observed:&Cell<u64>)->Result<Option<Self>>{
        let joints=value["joints"].as_array().map(Vec::as_slice).unwrap_or(&[]);
        let deformed=instances.iter().any(|i|!i.geometry.deformation.influences.is_empty()||!i.geometry.deformation.morphs.is_empty());
        if value.get("animations").is_some_and(|v|!v.is_null()){return Err("E_CAPABILITY: retained native animations require their explicit typed timeline".into());}
        if joints.is_empty()&&!deformed&&value.get("timeline").is_none(){return Ok(None);}
        let base=observed.get();let consumed=Cell::new(0u64);
        let admit=|amount:u64|->Result<()>{
            check(c)?;
            let next=consumed.get().checked_add(amount).filter(|n|*n<=budget.fragment_work)
                .ok_or("E_RESOURCE_EXHAUSTED: authored native rig and timeline work")?;
            observed.set(base.checked_add(next).ok_or("E_LIMIT: observed native timeline work")?);
            consumed.set(next);Ok(())
        };
        let start=instances.iter().map(|i|i.node).max().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: native rig node extent")?;
        let count=start.checked_add(joints.len()).filter(|n|*n<=budget.nodes).ok_or("E_LIMIT: native rig nodes")?;
        let mut bytes=count.checked_mul(192).and_then(|n|n.checked_add(joints.len().checked_mul(72)?)).filter(|n|*n<=limit).ok_or("E_LIMIT: native rig allocation")?;
        admit((count as u64).checked_mul(16).ok_or("E_LIMIT: authored rig node allocation work")?)?;
        let empty=Node{matrix:None,translation:[0.;3],rotation:[0.,0.,0.,1.],scale:[1.;3],weights:Vec::new(),skin:None,parent:None};
        let mut nodes=vec![empty;count];let mut names=BTreeMap::new();
        for(index,joint)in joints.iter().enumerate(){admit(48)?;if let Some(id)=joint["id"].as_str(){if names.insert(id,index).is_some(){return Err("E_IDENTITY: duplicate native joint".into());}}}
        for(index,joint)in joints.iter().enumerate(){
            admit(512)?;let translation=joint.get("translation").map(|v|serde_json::from_value::<V3>(v.clone())).transpose()?.unwrap_or([0.;3]);
            let scale=joint.get("scale").map(|v|serde_json::from_value::<V3>(v.clone())).transpose()?.unwrap_or([1.;3]);
            let rotation=if let Some(q)=joint.get("rotation"){quaternion(serde_json::from_value::<[f32;4]>(q.clone())?)?}
            else if let Some(angle)=joint["angle"].as_f64(){
                let axis=serde_json::from_value::<V3>(joint["axis"].clone())?;let length=dot(axis,axis).sqrt();
                if !angle.is_finite()||angle.abs()>f32::MAX as f64||!length.is_finite()||length<1e-12{return Err("E_RANGE: native joint angle/axis".into());}
                if let Some(limits)=joint["limits"].as_array(){if limits.len()!=2||limits[0].as_f64().is_none_or(|v|angle<v)||limits[1].as_f64().is_none_or(|v|angle>v){return Err("E_CONSTRAINT: native joint limit".into());}}
                let half=angle as f32*0.5;let axis=mul(axis,half.sin()/length);[axis[0],axis[1],axis[2],half.cos()]
            }else{[0.,0.,0.,1.]};
            if translation.iter().chain(scale.iter()).any(|n|!n.is_finite()){return Err("E_TYPE: finite native joint transform".into());}
            let parent=if joint["parent"].is_null(){None}else{Some(start+if let Some(index)=joint["parent"].as_u64(){let index=usize::try_from(index)?;if index>=joints.len(){return Err("E_SCOPE: native parent joint".into());}index}else{*names.get(joint["parent"].as_str().ok_or("E_TYPE: native parent joint")?).ok_or("E_SCOPE: native parent joint")?})};
            nodes[start+index]=Node{matrix:None,translation,rotation,scale,weights:Vec::new(),skin:None,parent};
        }
        let mut direct=BTreeSet::<&str>::new();
        let mut observed_joints=BTreeMap::<usize,bool>::new();
        if let Some(channels)=value["timeline"]["channels"].as_array(){
            for channel in channels{
                admit(64)?;
                if matches!(channel["nativeBinding"].as_str(),Some("observed-root-joint-skin"|"observed-stationary-joint-skin"|"observed-relative-joint-skin"|"observed-local-orientation-skin")){
                    let id=channel["target"]["id"].as_str().ok_or("E_BINDING: original fixed root joint identity")?;
                    let index=*names.get(id).ok_or("E_SCOPE: original observed root joint is absent")?;
                    if channel["target"]["kind"]!="joint"||observed_joints.insert(index,
                        matches!(channel["nativeBinding"].as_str(),Some("observed-root-joint-skin"|"observed-stationary-joint-skin"))).is_some(){
                        return Err("E_CONFLICT: original observed joint must have one retained hierarchy lane".into());
                    }
                    bytes=bytes.checked_add(96).filter(|n|*n<=limit).ok_or("E_LIMIT: retained observed joint index")?;
                }
                if super::component_pose::direct_channel(channel){
                    let id=channel["target"]["id"].as_str().ok_or("E_BINDING: explicit direct animated object identity")?;
                    if direct.insert(id){
                        bytes=bytes.checked_add(96).filter(|n|*n<=limit).ok_or("E_LIMIT: retained direct animated object index")?;
                    }
                }
            }
        }
        let graph=if super::component_pose::Hierarchy::requested(parts){
            bytes=bytes.checked_add(parts.len().checked_mul(384).ok_or("E_LIMIT: native rig object hierarchy storage")?)
                .filter(|n|*n<=limit).ok_or("E_LIMIT: native retained component graph and rig allocation")?;
            super::component_pose::Hierarchy::read(parts,&admit)?
        }else{None};
        let mut positive_skin=Vec::new();
        if !observed_joints.is_empty(){
            bytes=bytes.checked_add(joints.len().checked_mul(4).ok_or("E_LIMIT: original observed hinge scratch masks")?).filter(|n|*n<=limit).ok_or("E_LIMIT: original joint skin validation palette")?;
            admit(u64::try_from(joints.len())?)?;
            positive_skin.try_reserve_exact(joints.len())?;
            positive_skin.resize(joints.len(),false);
        }
        let mut materialized=BTreeSet::new();
        for (part_index,(part,instance)) in parts.iter().zip(instances).enumerate(){
            let targets=instance.geometry.deformation.morphs.len();
            let influences=(instance.geometry.deformation.influences.len()as u64).checked_mul(instance.geometry.positions.len()as u64)
                .and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: authored rig joint validation work")?;
            admit((targets as u64).checked_mul(32).and_then(|n|n.checked_add(influences)).and_then(|n|n.checked_add(256))
                .ok_or("E_LIMIT: authored rig component work")?)?;
            let weights=if let Some(v)=part.get("morphWeights").or_else(||part.get("morph_weights")){let values=v.as_array().filter(|v|v.len()==targets).ok_or("E_SHAPE: native morph weights")?;
                values.iter().map(|v|v.as_f64().filter(|v|v.is_finite()&&v.abs()<=f32::MAX as f64).map(|v|v as f32).ok_or_else(||"E_TYPE: native morph weight".into())).collect::<Result<Vec<_>>>()?
            }else{vec![0.;targets]};
            bytes=bytes.checked_add(targets*4).filter(|n|*n<=limit).ok_or("E_LIMIT: native morph weight memory")?;
            let skin=if instance.geometry.deformation.influences.is_empty(){None}else{if joints.is_empty(){return Err("E_INCOMPLETE: native skin has no owned joints".into());}Some(0)};
            for (indices,weights) in &instance.geometry.deformation.influences{
                if positive_skin.is_empty(){
                    if indices.iter().flatten().any(|i|usize::from(*i)>=joints.len()){return Err("E_SCOPE: native joint palette index".into());}
                    continue;
                }
                for (vertex,(js,ws)) in indices.iter().zip(weights).enumerate(){
                    if vertex%4096==0{check(c)?;}
                    admit(32)?;
                    for (&j,&w) in js.iter().zip(ws){
                        let slot=positive_skin.get_mut(usize::from(j)).ok_or("E_SCOPE: native joint palette index")?;
                        *slot|=w>0.;
                    }
                }
            }
            let rest=super::component_pose::Trs::rest(part)?;
            let has_direct=part["id"].as_str().is_some_and(|id|direct.contains(id));
            if (has_direct||rest.is_some())&&skin.is_some()||has_direct&&(!part["transform"].is_null()||!part["flatNodeMatrix"].is_null()){
                return Err("E_CONFLICT: direct object pose cannot own a skinned or original matrix component".into());
            }
            let trs=rest.unwrap_or_default();
            let matrix=if rest.is_some()||has_direct{None}else if graph.is_some(){Some(component_rest_matrix(part)?)}else{Some(instance.world)};
            let parent=graph.as_ref().and_then(|graph|graph.parents[part_index]).map(|id|instances[id].node);
            let node=Node{matrix,translation:trs.translation,rotation:trs.rotation,scale:trs.scale,weights,skin,parent};
            if !materialized.insert(instance.node){
                let previous=&nodes[instance.node];
                if graph.is_some()||previous.matrix!=node.matrix||previous.weights!=node.weights||previous.skin!=node.skin||
                    previous.translation!=node.translation||previous.rotation!=node.rotation||previous.scale!=node.scale{
                    return Err("E_CONFLICT: component primitives disagree about their node state".into());
                }
            }
            nodes[instance.node]=node;
        }
        admit((count as u64).checked_mul(256).ok_or("E_LIMIT: authored rig hierarchy work")?)?;
        let mut order=Vec::with_capacity(count);let mut pending=BTreeSet::new();let mut children=vec![Vec::new();count];
        for(index,node)in nodes.iter().enumerate(){if let Some(parent)=node.parent{children[parent].push(index);}else{pending.insert(index);}}
        while let Some(node)=pending.pop_first(){order.push(node);for child in &children[node]{pending.insert(*child);}}
        if order.len()!=count{return Err("E_INTEGRITY: cyclic native rig".into());}
        if !observed_joints.is_empty(){
            // The actually weighted palette can address descendants rather
            // than the root. Propagate real influence once up the validated
            // hierarchy; a declared but inactive skeleton is not evidence.
            for &node in order.iter().rev(){
                if node<start{continue;}
                admit(16)?;
                if let Some(parent)=nodes[node].parent{
                    if positive_skin[node-start]{positive_skin[parent-start]=true;}
                }
            }
            if observed_joints.keys().any(|&joint|!positive_skin[joint]){
                return Err("E_INCOMPLETE: original observed hinge owns no positively weighted posed geometry".into());
            }
            let mut active=vec![0u8;joints.len()];
            let mut nonstationary_ancestor=vec![false;joints.len()];
            let mut nonrigid_ancestor=vec![false;joints.len()];
            for row in value["timeline"]["channels"].as_array().into_iter().flatten(){
                admit(64)?;
                if row["target"]["kind"]=="joint"{
                    let id=row["target"]["id"].as_str().ok_or("E_IDENTITY: original hinge chain joint")?;
                    let index=*names.get(id).ok_or("E_SCOPE: original hinge chain missing actual joint")?;
                    active[index]|=if row["path"]=="scale"{3}else{1};
                }
            }
            for &node in &order{
                if node<start{continue;}
                admit(16)?;
                if let Some(parent)=nodes[node].parent{
                    nonstationary_ancestor[node-start]=nonstationary_ancestor[parent-start]||(active[parent-start]&1)!=0;
                    nonrigid_ancestor[node-start]=nonrigid_ancestor[parent-start]||(active[parent-start]&2)!=0||nodes[parent].scale!=[1.;3];
                }
            }
            if observed_joints.iter().any(|(&joint,&stationary)|nonrigid_ancestor[joint]||(stationary&&nonstationary_ancestor[joint])){
                return Err("E_CONFLICT: original world hinge cannot use a moving or nonrigid ancestor coordinate frame".into());
            }
        }
        let skins=if joints.is_empty(){Vec::new()}else{
            let matrices=value["inverse_bind_matrices"].as_array().filter(|v|v.len()==joints.len()).ok_or("E_INCOMPLETE: actual native inverse bind matrices")?;
            let mut inverse=Vec::with_capacity(joints.len());for matrix in matrices{admit(256)?;
                let matrix=serde_json::from_value::<M4>(matrix.clone())?;if matrix.iter().flatten().any(|n|!n.is_finite()){return Err("E_TYPE: finite inverse bind matrix".into());}
                inverse.push(if value["matrixConvention"]=="column-major"{matrix}else{std::array::from_fn(|column|std::array::from_fn(|row|matrix[row][column]))});
            }vec![Skin{joints:(start..start+joints.len()).collect(),inverse}]
        };
        let animations=if let Some(timeline)=value.get("timeline"){
            let dolly=&value["explicitNativeViewCamera"]["dolly"];
            let lights=&value["explicitNativeViewLighting"];
            let owns_view_motion=if !dolly.is_null(){
                crate::scene_camera_dolly::Dolly::count(dolly)?;true
            }else if lights["directional"].as_array().is_some_and(|rows|rows.iter().any(|light|
                !light["radianceTrack"].is_null()||!light["orientationTrack"].is_null())){
                super::light_timeline::count(lights)?>0
            }else{false};
            vec![native_timeline(timeline,value,parts,instances,materials,owns_view_motion,joints,&names,start,&nodes,&mut bytes,limit,c,&admit)?]
        }else{Vec::new()};
        Ok(Some(Self{nodes,order,skins,animations,bytes}))
    }
    pub fn load(doc:&gltf::Document,blob:&[u8],budget:&RenderBudget,limit:usize,c:&AtomicBool,observed:&Cell<u64>)->Result<Self>{
        fn exact<T>(input:impl IntoIterator<Item=T>,count:usize,c:&AtomicBool)->Result<Vec<T>>{
            let mut values=Vec::new();values.try_reserve_exact(count)?;
            for(index,value)in input.into_iter().enumerate(){
                if index%4096==0{check(c)?;}if index>=count{return Err("E_INTEGRITY: typed rig accessor overrun".into());}
                values.push(value);
            }
            if values.len()!=count{return Err("E_INTEGRITY: typed rig accessor underrun".into());}Ok(values)
        }
        let base=observed.get();let mut work=0u64;let mut bytes=std::mem::size_of::<Self>()+64;
        let admit=|retained:usize,temporary:usize,units:u64,bytes:&mut usize,work:&mut u64|->Result<()>{
            check(c)?;
            let next=bytes.checked_add(retained).and_then(|n|n.checked_add(if retained==0{0}else{64})).ok_or("E_LIMIT: retained GLB rig extent")?;
            if next.checked_add(temporary).is_none_or(|peak|peak>limit){return Err("E_RESOURCE_EXHAUSTED: simultaneous GLB rig and scratch memory".into());}
            let spent=work.checked_add(units).filter(|n|*n<=budget.fragment_work).ok_or("E_RESOURCE_EXHAUSTED: GLB rig construction work")?;
            observed.set(base.checked_add(spent).ok_or("E_LIMIT: observed GLB rig work")?);
            *bytes=next;*work=spent;Ok(())
        };
        let accessor_work=|accessor:gltf::accessor::Accessor<'_>|->Result<u64>{
            (accessor.count()as u64).checked_mul(accessor.size()as u64).and_then(|n|n.checked_mul(16))
                .and_then(|n|n.checked_add((accessor.sparse().map_or(0,|s|s.count()) as u64).checked_mul(64)?))
                .and_then(|n|n.checked_add(128)).ok_or_else(||"E_LIMIT: GLB typed accessor work".into())
        };
        let node_count=doc.nodes().count();
        if node_count>budget.nodes{return Err("E_LIMIT: rig nodes".into());}
        admit(node_count.checked_mul(std::mem::size_of::<Node>()).ok_or("E_LIMIT: GLB rig node slots")?,0,128,&mut bytes,&mut work)?;
        let mut nodes=Vec::new();nodes.try_reserve_exact(node_count)?;
        for node in doc.nodes(){
            let morph_count=node.mesh().and_then(|m|m.primitives().next()).map_or(0,|p|p.morph_targets().len());
            let declared=node.weights().or_else(||node.mesh().and_then(|m|m.weights()));
            if declared.is_some_and(|weights|weights.len()!=morph_count){return Err("E_INTEGRITY: native morph weights".into());}
            let weights_bytes=morph_count.checked_mul(4).ok_or("E_LIMIT: rig morph weights memory")?;
            admit(weights_bytes,0,512u64.checked_add((morph_count as u64).checked_mul(16).ok_or("E_LIMIT: rig morph weight work")?)
                .ok_or("E_LIMIT: rig node work")?,&mut bytes,&mut work)?;
            let transform=node.transform();let (translation,rotation,scale)=transform.clone().decomposed();
            let matrix=match transform{gltf::scene::Transform::Matrix{matrix}=>Some(matrix),_=>None};
            if translation.iter().chain(rotation.iter()).chain(scale.iter()).any(|n|!n.is_finite())||matrix.as_ref().is_some_and(|m|m.iter().flatten().any(|n|!n.is_finite())){
                return Err("E_INTEGRITY: native rig node transform".into());
            }
            let weights=if let Some(values)=declared{if values.iter().any(|n|!n.is_finite()){return Err("E_INTEGRITY: native morph weights".into());}
                exact(values.iter().copied(),morph_count,c)?}else{exact(std::iter::repeat_n(0.,morph_count),morph_count,c)?};
            nodes.push(Node{matrix,translation,rotation,scale,weights,skin:node.skin().map(|s|s.index()),parent:None});
        }
        let order={
            let scratch=node_count.checked_mul(192).ok_or("E_LIMIT: rig hierarchy scratch")?;
            admit(node_count.checked_mul(std::mem::size_of::<usize>()).ok_or("E_LIMIT: rig node order")?,scratch,
                (node_count as u64).checked_mul(512).ok_or("E_LIMIT: rig hierarchy work")?,&mut bytes,&mut work)?;
            for node in doc.nodes(){for child in node.children(){
                check(c)?;let entry=nodes.get_mut(child.index()).ok_or("E_INTEGRITY: rig child")?;
                if entry.parent.replace(node.index()).is_some(){return Err("E_INTEGRITY: multiply parented rig node".into());}
            }}
            let mut order=Vec::new();order.try_reserve_exact(node_count)?;
            let mut pending=BTreeSet::new();
            for(i,node)in nodes.iter().enumerate(){if node.parent.is_none(){pending.insert(i);}}
            let mut children=vec![Vec::new();node_count];for(i,node)in nodes.iter().enumerate(){if let Some(p)=node.parent{children[p].push(i);}}
            while let Some(node)=pending.pop_first(){check(c)?;order.push(node);for child in &children[node]{pending.insert(*child);}}
            if order.len()!=node_count{return Err("E_INTEGRITY: cyclic rig hierarchy".into());}order
        };
        let skin_count=doc.skins().count();
        admit(skin_count.checked_mul(std::mem::size_of::<Skin>()).ok_or("E_LIMIT: GLB skin slots")?,0,0,&mut bytes,&mut work)?;
        let mut skins=Vec::new();skins.try_reserve_exact(skin_count)?;
        for skin in doc.skins(){
            let joint_count=skin.joints().count();
            if joint_count==0||joint_count>budget.nodes{return Err("E_LIMIT: rig joint set".into());}
            let joint_bytes=joint_count.checked_mul(std::mem::size_of::<usize>()).ok_or("E_LIMIT: joint index memory")?;
            admit(joint_bytes,joint_count.checked_mul(96).ok_or("E_LIMIT: joint uniqueness scratch")?,
                (joint_count as u64).checked_mul(128).ok_or("E_LIMIT: joint index work")?,&mut bytes,&mut work)?;
            let joints=exact(skin.joints().map(|node|node.index()),joint_count,c)?;
            if joints.iter().copied().collect::<BTreeSet<_>>().len()!=joint_count{return Err("E_INTEGRITY: duplicate rig joints".into());}
            let inverse_bytes=joint_count.checked_mul(std::mem::size_of::<M4>()).ok_or("E_LIMIT: inverse bind matrices")?;
            let inverse=if let Some(accessor)=skin.inverse_bind_matrices(){
                if accessor.count()!=joint_count||accessor.size()!=std::mem::size_of::<M4>(){return Err("E_INTEGRITY: inverse bind matrix accessor extent".into());}
                admit(inverse_bytes,0,accessor_work(accessor)?,&mut bytes,&mut work)?;
                let reader=skin.reader(|buffer|if buffer.index()==0{Some(blob)}else{None});
                exact(reader.read_inverse_bind_matrices().ok_or("E_INTEGRITY: inverse bind matrix accessor unavailable")?,joint_count,c)?
            }else{
                admit(inverse_bytes,0,(joint_count as u64).checked_mul(16).ok_or("E_LIMIT: implicit bind work")?,&mut bytes,&mut work)?;
                exact(std::iter::repeat_n(IDENTITY,joint_count),joint_count,c)?
            };
            if inverse.iter().flatten().flatten().any(|n|!n.is_finite()){return Err("E_INTEGRITY: inverse bind matrix value".into());}
            skins.push(Skin{joints,inverse});
        }
        let animation_count=doc.animations().len();
        if animation_count>1024{return Err("E_LIMIT: animation clips".into());}
        admit(animation_count.checked_mul(std::mem::size_of::<Animation>()).ok_or("E_LIMIT: GLB animation slots")?,0,0,&mut bytes,&mut work)?;
        let mut animations=Vec::new();animations.try_reserve_exact(animation_count)?;
        for animation in doc.animations(){
            let channel_count=animation.channels().count();
            if channel_count==0||channel_count>65536{return Err("E_LIMIT: animation channel count".into());}
            let name=animation.name().unwrap_or("Animation");
            let temporary=channel_count.checked_mul(96).ok_or("E_LIMIT: rig channel uniqueness scratch")?;
            admit(channel_count.checked_mul(std::mem::size_of::<Channel>()).and_then(|n|n.checked_add(name.len())).ok_or("E_LIMIT: retained animation metadata")?,
                temporary,(channel_count as u64).checked_mul(128).ok_or("E_LIMIT: rig channel metadata work")?,&mut bytes,&mut work)?;
            let mut channels=Vec::new();channels.try_reserve_exact(channel_count)?;
            let mut start=f64::INFINITY;let mut end=0f64;let mut bindings=BTreeSet::new();
            for channel in animation.channels(){
                check(c)?;let target=channel.target();let node=target.node().index();let property=match target.property(){
                    gltf::animation::Property::Translation=>Property::Translation,gltf::animation::Property::Rotation=>Property::Rotation,
                    gltf::animation::Property::Scale=>Property::Scale,gltf::animation::Property::MorphTargetWeights=>Property::Weights,
                };
                if !bindings.insert((node,property as u8)){return Err("E_CONFLICT: repeated animation property channel".into());}
                if nodes[node].matrix.is_some()&&property!=Property::Weights{return Err("E_INTEGRITY: animated TRS targets a matrix node".into());}
                let interpolation=match channel.sampler().interpolation(){gltf::animation::Interpolation::Step=>Interpolation::Step,
                    gltf::animation::Interpolation::Linear=>Interpolation::Linear,gltf::animation::Interpolation::CubicSpline=>Interpolation::Cubic};
                let components=match property{Property::Rotation=>4,Property::Weights=>nodes[node].weights.len(),_=>3};
                if components==0||components>256{return Err("E_INTEGRITY: animation component count".into());}
                let input=channel.sampler().input();let count=input.count();
                if count==0||count>10_000_000{return Err("E_LIMIT: animation timestamps".into());}
                let multiplicity=if interpolation==Interpolation::Cubic{3}else{1};
                let scalars=count.checked_mul(components).and_then(|n|n.checked_mul(multiplicity)).ok_or("E_LIMIT: animation sampler extent")?;
                let output=channel.sampler().output();let scalar_width=if property==Property::Weights{1}else{components};
                if output.count().checked_mul(scalar_width)!=Some(scalars){return Err("E_INTEGRITY: animation output accessor extent".into());}
                let reader=channel.reader(|buffer|if buffer.index()==0{Some(blob)}else{None});
                admit(count.checked_mul(8).ok_or("E_LIMIT: animation clock memory")?,temporary,accessor_work(input)?,&mut bytes,&mut work)?;
                let times=exact(reader.read_inputs().ok_or("E_INTEGRITY: animation time sampler")?.map(f64::from),count,c)?;
                if times.iter().any(|t|!t.is_finite()||*t<0.)||times.windows(2).any(|w|w[0]>=w[1]){return Err("E_INTEGRITY: strictly ordered animation time".into());}
                admit(scalars.checked_mul(4).ok_or("E_LIMIT: animation samples memory")?,temporary,accessor_work(output)?,&mut bytes,&mut work)?;
                let values=match reader.read_outputs().ok_or("E_INTEGRITY: animation output sampler")?{
                    gltf::animation::util::ReadOutputs::Translations(v) if property==Property::Translation=>exact(v.flatten(),scalars,c)?,
                    gltf::animation::util::ReadOutputs::Scales(v) if property==Property::Scale=>exact(v.flatten(),scalars,c)?,
                    gltf::animation::util::ReadOutputs::Rotations(v) if property==Property::Rotation=>exact(v.into_f32().flatten(),scalars,c)?,
                    gltf::animation::util::ReadOutputs::MorphTargetWeights(v) if property==Property::Weights=>exact(v.into_f32(),scalars,c)?,
                    _=>return Err("E_INTEGRITY: animation output type".into()),
                };
                if values.iter().any(|v|!v.is_finite()){return Err("E_INTEGRITY: animation sample value".into());}
                start=start.min(times[0]);end=end.max(times[count-1]);channels.push(Channel{node,property,interpolation,times,values,components});
            }
            animations.push(Animation{name:name.into(),channels,surfaces:Vec::new(),coordinate:None,material:None,portable_material:None,start,end,clock:None});
        }
        check(c)?;Ok(Self{nodes,order,skins,animations,bytes})
    }
    pub(super) fn attach_portable_material(mut self,import:&portable_material::Imported,doc:&gltf::Document,blob:&[u8],
        materials:&[Material],instances:&[Instance],optic_clock:Option<[f64;2]>,limit:usize,work:&Cell<u64>,work_limit:u64,c:&AtomicBool)->Result<Self>{
        let mut metadata=0usize;
        for clip in &import.clips{
            check(c)?;
            let clock=clip.clock.as_ref().map(|value|crate::native_program::value_bytes(value,limit as u64,0)).transpose()?.unwrap_or(0);
            metadata=metadata.checked_add(std::mem::size_of::<Animation>()).and_then(|v|v.checked_add(clip.name.len()))
                .and_then(|v|v.checked_add(usize::try_from(clock.checked_mul(2)?).ok()?)).and_then(|v|v.checked_add(1024))
                .ok_or("E_LIMIT: actual GLB pointer animation metadata and retained clock")?;
        }
        self.bytes=self.bytes.checked_add(metadata).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: simultaneous GLB rig and pointer animation metadata")?;
        let mut current=std::mem::take(&mut self.animations).into_iter().enumerate();
        let mut clips=Vec::new();clips.try_reserve_exact(import.clips.len())?;
        for (i,clip) in import.clips.iter().enumerate(){
            check(c)?;
            let previous=if let Some(index)=clip.core{
                let (actual,core)=current.next().ok_or("E_INTEGRITY: original native core animation missing after pointer admission")?;
                if actual!=index{return Err("E_INTEGRITY: original native core animation order changed".into());}
                Some(core)
            }else{None};
            let (pointer,start,end,used)=portable_material::Tracks::load(clip,doc,blob,materials,instances,
                limit-self.bytes,work,work_limit,c)?;
            self.bytes=self.bytes.checked_add(used).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual GLB pointer charts")?;
            let mut merged=previous.unwrap_or_else(||Animation{name:clip.name.clone(),channels:Vec::new(),surfaces:Vec::new(),
                coordinate:None,material:None,portable_material:None,start:f64::INFINITY,end:0.,clock:None});
            if pointer.is_some(){merged.start=merged.start.min(start);merged.end=merged.end.max(end);}
            if i==0{
                if let Some([start,end])=optic_clock{
                    merged.start=merged.start.min(start);merged.end=merged.end.max(end);
                }
            }
            if !merged.start.is_finite()||merged.end<merged.start{return Err("E_CLOCK: actual combined glTF animation clock".into());}
            merged.portable_material=pointer;merged.clock=clip.clock.clone();
            clips.push(merged);
        }
        if current.next().is_some(){return Err("E_INTEGRITY: an unbound core glTF animation was not admitted".into());}
        self.animations=clips;Ok(self)
    }
    pub fn describe(&self)->Value{json!({"nodes":self.nodes.len(),"skins":self.skins.len(),"decodedBytes":self.bytes,
        "clips":self.animations.iter().enumerate().map(|(i,a)|json!({"index":i,"name":a.name,"start":a.start,"end":a.end,"channels":a.channels.len(),"surfaceTracks":a.surfaces.len(),"materialChannels":a.material.as_ref().map_or(0,material_timeline::Track::len)+a.portable_material.as_ref().map_or(0,portable_material::Tracks::len),
            "conventionalMaterialPointer":a.portable_material.as_ref().is_some_and(|track|track.len()>0),
            "conventionalCameraLensChannels":a.portable_material.as_ref().map_or(0,portable_material::Tracks::lens_count),
            "conventionalPunctualLightChannels":a.portable_material.as_ref().map_or(0,portable_material::Tracks::punctual_count),
            "mechanicalCoordinatePath":a.coordinate.is_some(),"clock":a.clock})).collect::<Vec<_>>(),
        "interpolation":["STEP","LINEAR","CUBICSPLINE"],"rotation":"quaternion spherical interpolation; normalized cubic output",
        "deformation":"authored morph deltas followed by normalized linear blend skinning","canonicalState":"original bind buffers and transforms retained"})}
    fn pose(&self,view:&NativeView,c:&AtomicBool)->Result<(Vec<Node>,Vec<M4>)>{
        let mut nodes=self.nodes.clone();
        if let Some(index)=view.animation{
            let animation=self.animations.get(index).ok_or("E_RANGE: native animation index")?;
            let time=animation_time(animation,view);
            for channel in &animation.channels{
                check(c)?;let value=sample(channel,time)?;let node=&mut nodes[channel.node];
                match channel.property{Property::Translation=>node.translation=value.try_into().map_err(|_|"E_SHAPE: translation")?,
                    Property::Rotation=>node.rotation=quaternion(value.try_into().map_err(|_|"E_SHAPE: rotation")?)?,
                    Property::Scale=>node.scale=value.try_into().map_err(|_|"E_SHAPE: scale")?,Property::Weights=>node.weights=value,}
            }
            if let Some(track)=&animation.coordinate{let coordinates=track.sample(time,c)?;track.pose(&coordinates,&mut nodes)?;}
        }
        let mut world=vec![IDENTITY;nodes.len()];
        for &i in &self.order{check(c)?;let node=&nodes[i];let local=match node.matrix{Some(m)=>m,None=>trs(node.translation,quaternion(node.rotation)?,node.scale)};
            world[i]=node.parent.map_or(local,|parent|matmul(world[parent],local));
            if world[i].iter().flatten().any(|n|!n.is_finite()){return Err("E_MATERIALIZATION: animated transform overflow".into());}
        }Ok((nodes,world))
    }
}
fn animation_time(animation:&Animation,view:&NativeView)->f64{
    if view.loop_animation&&animation.end>animation.start{animation.start+(view.time-animation.start).rem_euclid(animation.end-animation.start)}else{view.time.clamp(animation.start,animation.end)}
}
fn quaternion(q:[f32;4])->Result<[f32;4]>{
    let length=q.iter().map(|v|v*v).sum::<f32>().sqrt();if !length.is_finite()||length<1e-12{return Err("E_INTEGRITY: degenerate rotation quaternion".into());}Ok(q.map(|v|v/length))
}
pub(super) fn component_trs_matrix(value:super::component_pose::Trs)->Result<M4>{
    Ok(trs(value.translation,quaternion(value.rotation)?,value.scale))
}
pub(super) fn component_rest_matrix(part:&Value)->Result<M4>{
    if let Some(rest)=super::component_pose::Trs::rest(part)?{return component_trs_matrix(rest);}
    let matrix=part.get("transform").filter(|v|!v.is_null()).map(|v|serde_json::from_value::<M4>(v.clone())).transpose()?;
    let matrix=matrix.map(|m|if part["matrixConvention"]=="column-major"{m}
        else{std::array::from_fn(|i|std::array::from_fn(|j|m[j][i]))}).unwrap_or(IDENTITY);
    if matrix.iter().flatten().any(|n|!n.is_finite()){
        return Err("E_TYPE: finite ordinary component rest matrix".into());
    }
    Ok(matrix)
}
fn trs(t:V3,q:[f32;4],s:V3)->M4{
    let[x,y,z,w]=q;let mut result=IDENTITY;
    result[0]=[(1.-2.*(y*y+z*z))*s[0],2.*(x*y+z*w)*s[0],2.*(x*z-y*w)*s[0],0.];
    result[1]=[2.*(x*y-z*w)*s[1],(1.-2.*(x*x+z*z))*s[1],2.*(y*z+x*w)*s[1],0.];
    result[2]=[2.*(x*z+y*w)*s[2],2.*(y*z-x*w)*s[2],(1.-2.*(x*x+y*y))*s[2],0.];result[3]=[t[0],t[1],t[2],1.];result
}
struct ArcBasis{start:[f64;4],direction:[f64;4],angle:Option<(f64,f64)>}
fn linear_rotation_basis(a:&[f32],b:&[f32])->Result<ArcBasis>{
    let unit=|value:&[f32]|->Result<[f64;4]>{
        let q:[f32;4]=value.try_into().map_err(|_|"E_SHAPE: quaternion sample")?;
        let q=q.map(f64::from);let length=q.iter().map(|v|v*v).sum::<f64>().sqrt();
        if !length.is_finite()||length<1e-12{return Err("E_INTEGRITY: degenerate rotation quaternion".into());}
        Ok(q.map(|v|v/length))
    };
    let a=unit(a)?;let mut z=unit(b)?;
    let mut cosine=(0..4).map(|i|a[i]*z[i]).sum::<f64>();
    if cosine<0.{z=z.map(|v|-v);cosine=-cosine;}
    let tangent:[f64;4]=std::array::from_fn(|i|z[i]-cosine*a[i]);
    let sine=tangent.iter().map(|v|v*v).sum::<f64>().sqrt();
    if sine<1e-12{return Ok(ArcBasis{start:a,direction:std::array::from_fn(|i|z[i]-a[i]),angle:None});}
    let angle=libm::atan2(sine,cosine);
    if !angle.is_finite()||angle<0.||angle>std::f64::consts::FRAC_PI_2+2.*f64::EPSILON{
        return Err("E_NUMERIC: finite shortest quaternion arc extent".into());
    }
    Ok(ArcBasis{start:a,direction:tangent,angle:Some((angle,sine))})
}
trait ArcNumber:Copy{
    fn literal(n:f64)->Self;
    fn plus(self,v:Self)->Self;
    fn times(self,v:Self)->Self;
    fn over(self,v:Self)->Self;
    fn negate(self)->Self;
}
impl ArcNumber for f64{
    fn literal(n:f64)->Self{n}
    fn plus(self,v:Self)->Self{self+v}
    fn times(self,v:Self)->Self{self*v}
    fn over(self,v:Self)->Self{self/v}
    fn negate(self)->Self{-self}
}
impl ArcNumber for DirectedArc{
    fn literal(n:f64)->Self{Self::exact(n)}
    fn plus(self,v:Self)->Self{self.add(v)}
    fn times(self,v:Self)->Self{self.mul(v)}
    fn over(self,v:Self)->Self{self.div(v)}
    fn negate(self)->Self{self.neg()}
}
/// The native evaluator and the independent interval engine use this same
/// ordered short-arc arithmetic on binary64 and directed intervals. The
/// mathematical domain is at most pi/2; twelve alternating terms after
/// each leading term put truncation well below final binary32 precision.
/// No value returned by a varying-time libm call needs a guessed error.
fn arc_sine_cosine<T:ArcNumber>(angle:T)->[T;2]{
    let square=angle.times(angle);let mut sine=angle;let mut cosine=T::literal(1.);
    let mut sin_term=sine;let mut cos_term=cosine;
    for n in 1..=12{
        let even=2*n;
        sin_term=sin_term.negate().times(square).over(T::literal((even*(even+1))as f64));
        cos_term=cos_term.negate().times(square).over(T::literal((even*(even-1))as f64));
        sine=sine.plus(sin_term);cosine=cosine.plus(cos_term);
    }
    [sine,cosine]
}
fn sample(channel:&Channel,time:f64)->Result<Vec<f32>>{
    let n=channel.times.len();let lower=channel.times.partition_point(|t|*t<=time).saturating_sub(1).min(n-1);let upper=(lower+1).min(n-1);
    let span=channel.times[upper]-channel.times[lower];let u=if span>0.{((time-channel.times[lower])/span).clamp(0.,1.)}else{0.};
    let components=channel.components;let stride=components*if channel.interpolation==Interpolation::Cubic{3}else{1};
    let center=if channel.interpolation==Interpolation::Cubic{components}else{0};
    let a=&channel.values[lower*stride+center..lower*stride+center+components];
    let b=&channel.values[upper*stride+center..upper*stride+center+components];
    if lower==upper||channel.interpolation==Interpolation::Step{return Ok(a.to_vec());}
    if channel.interpolation==Interpolation::Cubic{
        let out=&channel.values[lower*stride+2*components..lower*stride+3*components];let incoming=&channel.values[upper*stride..upper*stride+components];
        return sample_cubic_components(a,b,out,incoming,span,u);
    }
    let phase=if span>0.{((time-channel.times[lower])/span).clamp(0.,1.)}else{0.};
    sample_linear_pose(a,b,phase,channel.property==Property::Rotation)
}
fn sample_cubic_components(a:&[f32],z:&[f32],out:&[f32],incoming:&[f32],span:f64,u:f64)->Result<Vec<f32>>{
    let width=a.len();if width==0||[z.len(),out.len(),incoming.len()].iter().any(|&v|v!=width){return Err("E_SHAPE: actual cubic component roster".into());}
    let u2=u*u;let u3=u2*u;
    // Evaluate the affine Hermite partition in binary64, then materialize
    // once to the GLB coordinate precision. The previous binary32 basis
    // amplified roundoff around a real rest/bind offset, and could falsely
    // reject a transferred subframe skin even when its authored control law
    // was unchanged. Keep a constant coordinate exact by construction.
    let h=-2.*u3+3.*u2;
    let values=(0..width).map(|k|(f64::from(a[k])+h*(f64::from(z[k])-f64::from(a[k]))+(u3-2.*u2+u)*span*f64::from(out[k])+(u3-u2)*span*f64::from(incoming[k]))as f32).collect::<Vec<_>>();
    if values.iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: cubic animation overflow".into());}Ok(values)
}
/// Use the actual retained GLB cubic morph sampling arithmetic for owned
/// transfer/qualification, rather than a second idealized polynomial.
pub(super) fn sample_portable_cubic_weights(times:&[f32],values:&[f32],width:usize,time:f64)->Result<Vec<f32>>{
    let stride=width.checked_mul(3).ok_or("E_LIMIT: actual cubic component extent")?;
    if width==0||times.is_empty()||times.len().checked_mul(stride)!=Some(values.len()){return Err("E_SHAPE: actual cubic morph projection".into())}
    let lower=times.partition_point(|t|f64::from(*t)<=time).saturating_sub(1).min(times.len()-1);let upper=(lower+1).min(times.len()-1);
    let a=&values[lower*stride+width..lower*stride+2*width];
    if upper==lower{return Ok(a.to_vec())}
    let z=&values[upper*stride+width..upper*stride+2*width];let out=&values[lower*stride+2*width..(lower+1)*stride];let incoming=&values[upper*stride..upper*stride+width];
    let span=f64::from(times[upper])-f64::from(times[lower]);
    if !span.is_finite()||span<=0.{return Err("E_CLOCK: distinct actual cubic morph keys".into())}
    sample_cubic_components(a,z,out,incoming,span,((time-f64::from(times[lower]))/span).clamp(0.,1.))
}
/// Native cubic TRS readback uses exactly the materialized renderer
/// interpolation and quaternion normalization, never an approximate slerp.
pub(super) fn sample_portable_cubic_pose(times:&[f32],values:&[f32],width:usize,rotation:bool,time:f64)->Result<Vec<f32>>{
    let value=sample_portable_cubic_weights(times,values,width,time)?;
    if rotation{Ok(quaternion(value.try_into().map_err(|_|"E_SHAPE: actual cubic quaternion width")?)?.to_vec())}else{Ok(value)}
}
fn sample_linear_pose(a:&[f32],b:&[f32],phase:f64,rotation:bool)->Result<Vec<f32>>{
    if rotation{
        let arc=linear_rotation_basis(a,b)?;
        let value=if let Some((angle,norm))=arc.angle{
            let [sine,first]=arc_sine_cosine(phase*angle);
            let second=sine/norm;
            std::array::from_fn(|k|(arc.start[k]*first+arc.direction[k]*second)as f32)
        }else{
            std::array::from_fn(|k|(arc.start[k]+phase*arc.direction[k])as f32)
        };
        return Ok(quaternion(value)?.to_vec());
    }
    // A mathematically exact held key is not a new binary32 coordinate.
    // Avoid a rounding perturbation when opening/closing a portable hold.
    let u=phase as f32;
    Ok(a.iter().zip(b).map(|(&a,&b)|if a==b{a}else{a*(1.-u)+b*u}).collect())
}

/// The native interpolation admission uses the same numerical sampler as
/// the actual retained GLB renderer. No independent approximate slerp.
pub(super) fn sample_portable_pose(times:&[f32],values:&[f32],width:usize,rotation:bool,linear:bool,time:f64)->Result<Vec<f32>>{
    let n=times.len();
    if n==0||width==0||rotation&&width!=4||n.checked_mul(width)!=Some(values.len()){
        return Err("E_SHAPE: actual portable pose projection".into());
    }
    let lower=times.partition_point(|t|f64::from(*t)<=time).saturating_sub(1).min(n-1);
    let upper=(lower+1).min(n-1);
    let a=&values[lower*width..(lower+1)*width];
    if upper==lower||!linear{return Ok(a.to_vec());}
    let z=&values[upper*width..(upper+1)*width];
    let span=f64::from(times[upper])-f64::from(times[lower]);
    if !span.is_finite()||span<=0.{return Err("E_CLOCK: distinct actual portable keys".into());}
    sample_linear_pose(a,z,((time-f64::from(times[lower]))/span).clamp(0.,1.),rotation)

}

#[cfg(test)]
pub(super) fn evaluate(asset:&Asset,view:&NativeView,budget:&RenderBudget,c:&AtomicBool,observed:&Cell<u64>)->Result<Asset>{
    evaluate_observed_optics(asset,view,budget,c,observed,None,&mut None,&mut [],None)
}
pub(super) fn evaluate_observed_optics(asset:&Asset,view:&NativeView,budget:&RenderBudget,c:&AtomicBool,observed:&Cell<u64>,
    authored_camera:Option<(usize,usize)>,authored_camera_state:&mut Option<(M4,Option<f32>)>,authored_lights:&mut[authored_lights::PosedLight],expressions:Option<&super::expression_surface::Bound<'_>>)->Result<Asset>{
    let Some(rig)=&asset.rig else{return Ok(asset.clone())};
    let admit=|amount:u64|->Result<()>{
        check(c)?;observed.set(observed.get().checked_add(amount).filter(|n|*n<=budget.fragment_work)
            .ok_or("E_RESOURCE_EXHAUSTED: posed scene numerical work")?);Ok(())
    };
    let animation=view.animation.map(|index|rig.animations.get(index).ok_or("E_RANGE: native animation index")).transpose()?;
    let node_work=rig.nodes.iter().try_fold(0u64,|sum,node|sum.checked_add(512)?
        .checked_add((node.weights.len()as u64).checked_mul(16)?)).ok_or("E_LIMIT: posed rig node work")?;
    let channel_work=animation.map(|clip|clip.channels.iter().try_fold(0u64,|sum,channel|
        sum.checked_add(128)?.checked_add((channel.components as u64).checked_mul(64)?)?
            .checked_add(u64::from(usize::BITS-channel.times.len().leading_zeros())*8)?
            .checked_add(if channel.property==Property::Rotation&&channel.interpolation==Interpolation::Linear{768}else{0})).ok_or("E_LIMIT: posed sample work")).transpose()?.unwrap_or(0);
    let sample_bytes=animation.and_then(|clip|clip.coordinate.as_ref()).map(|track|track.scratch_bytes()).transpose()?.unwrap_or(0) as u64;
    let sample_work=sample_bytes.checked_mul(32).ok_or("E_LIMIT: posed coordinate sample work")?;
    let mut coordinate_scratch=0usize;for animation in &rig.animations{if let Some(track)=&animation.coordinate{coordinate_scratch=coordinate_scratch.max(track.scratch_bytes()?);}}
    let material_scratch=if animation.is_some_and(|clip|clip.material.is_some()||clip.portable_material.as_ref().is_some_and(|track|track.len()>0)){
        asset.materials.len().checked_mul(std::mem::size_of::<Material>()).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: simultaneous source and posed materials")?
    }else{0};
    let scratch=rig.nodes.len().checked_mul(256).and_then(|n|n.checked_add(rig.nodes.iter().map(|n|n.weights.len()*4).sum::<usize>())).and_then(|n|n.checked_add(coordinate_scratch))
        .ok_or("E_LIMIT: posed rig scratch")?;
    // Every pose clones the mutable scene shell, even with no material
    // track. Pixel, geometry and rig Arc payloads remain shared; labels,
    // face assignments, mip tables and compile-time material slots do not.
    let mut cloned=RetainedScene(0);cloned.asset_clone_shell(asset)?;
    let mut retained=RetainedScene(0);retained.asset(asset)?;
    let mut bytes=usize::try_from(retained.0.checked_add(cloned.0).ok_or("E_LIMIT: source and posed scene residency")?)?.checked_add(scratch)
        .filter(|n|*n<=budget.decoded_bytes).ok_or("E_LIMIT: posed aggregate memory")?;
    admit(node_work.checked_add(channel_work).and_then(|n|n.checked_add(sample_work))
        .and_then(|n|n.checked_add(cloned.0.div_ceil(8))).ok_or("E_LIMIT: posed scene initialization work")?)?;
    let(nodes,world)=rig.pose(view,c)?;
    for state in authored_lights{
        admit(128)?;
        state.world=*world.get(state.node).ok_or("E_BINDING: original active light is absent from evaluated scene hierarchy")?;
        if let Some((clip,track))=animation.and_then(|clip|clip.portable_material.as_ref().map(|track|(clip,track))){
            state.sample=track.punctual(state.slot,animation_time(clip,view),&admit)?;
        }
    }
    if let Some((node,camera))=authored_camera{
        admit(128)?;
        let lens=animation.and_then(|clip|clip.portable_material.as_ref().map(|track|(clip,track)))
            .map(|(clip,track)|track.lens(camera,animation_time(clip,view),&admit)).transpose()?.flatten();
        *authored_camera_state=Some((*world.get(node).ok_or("E_BINDING: original active camera is absent from evaluated scene hierarchy")?,lens));
    }
    let mut result=asset.clone();result.rig=None;
    if let Some((clip,track))=animation.and_then(|clip|clip.material.as_ref().map(|track|(clip,track))){
        admit(u64::try_from(material_scratch)?.div_ceil(8))?;
        track.apply(animation_time(clip,view),view.exact_material_step_time,&mut result.materials,&admit)?;
    }
    if let Some((clip,track))=animation.and_then(|clip|clip.portable_material.as_ref().map(|track|(clip,track))){
        admit(u64::try_from(material_scratch)?.div_ceil(8))?;
        track.apply(animation_time(clip,view),&mut result.materials,&admit)?;
    }
    let coordinate_track=animation.and_then(|clip|clip.coordinate.as_ref());
    let coordinates=if let(Some(clip),Some(track))=(animation,coordinate_track){admit(sample_work)?;Some(track.sample(animation_time(clip,view),c)?)}else{None};
    let mut bounds=[[f32::INFINITY;3],[f32::NEG_INFINITY;3]];
    for instance in &mut result.instances{
        check(c)?;let node=&nodes[instance.node];let source=&instance.geometry;
        let surface=animation.and_then(|clip|clip.surfaces.iter().find(|track|track.node==instance.node&&track.primitive==instance.primitive).map(|track|(track,animation_time(clip,view))));
        let coordinate_surface=coordinate_track.and_then(|track|track.surface(instance.node,instance.primitive));
        let has_deformation=node.skin.is_some()||!source.deformation.morphs.is_empty();
        let expression=expressions.and_then(|path|path.rows(instance.mesh));
        if expression.is_some()&&(surface.is_some()||coordinate_surface.is_some()||has_deformation){
            return Err("E_CONFLICT: exact original expression pose cannot also own a cloth, skin, morph or direct XYZ surface".into());
        }
        let geometry_work=if expression.is_some()||surface.is_some()||coordinate_surface.is_some(){
            (source.positions.len()as u64).checked_mul(256)
                .and_then(|n|n.checked_add((source.triangles.len()as u64).checked_mul(512)?))
        }else if has_deformation{
            let per_vertex=256u64.checked_add((source.deformation.morphs.len()as u64).checked_mul(128).ok_or("E_LIMIT: morph work")?)
                .and_then(|n|n.checked_add((source.deformation.influences.len()as u64).checked_mul(512)?)).ok_or("E_LIMIT: skin influences work")?;
            let joints=node.skin.and_then(|index|rig.skins.get(index)).map_or(0,|skin|skin.joints.len())as u64;
            (source.positions.len()as u64).checked_mul(per_vertex).and_then(|n|n.checked_add(joints.checked_mul(512)?))
        }else{(source.positions.len()as u64).checked_mul(32)}.ok_or("E_LIMIT: posed component work")?;
        admit(geometry_work.checked_add(512).ok_or("E_LIMIT: posed component work")?)?;
        if expression.is_some()||surface.is_some()||coordinate_surface.is_some(){
            // Cloth samples already contain the final world-space solution.
            // Applying the owning joint or component transform again would
            // incorrectly double the file's solved motion.
            let per_vertex=24+source.tangents.as_ref().map_or(0,|_|16)+source.colors.as_ref().map_or(0,|_|16)+source.uvs.len()*8;
            let extent=source.positions.len().checked_mul(per_vertex).and_then(|n|n.checked_add(source.triangles.len().checked_mul(12)?))
                .and_then(|n|n.checked_add(source.deformation.bytes())).ok_or("E_LIMIT: posed final surface bytes")?;
            bytes=bytes.checked_add(extent).filter(|n|*n<=budget.decoded_bytes).ok_or("E_LIMIT: posed final surface memory")?;
            let mut geometry=(**source).clone();
            if let Some(rows)=expression{
                let path=expressions.ok_or("E_INVARIANT: exact original expression pose")?;
                let values=coordinates.as_deref().ok_or("E_BINDING: actual retained mechanical coordinate path")?;
                let time=animation.map(|clip|animation_time(clip,view)).ok_or("E_CLOCK: actual original expression pose clock")?;
                if rows.len()!=geometry.positions.len(){return Err("E_BINDING: original expression position extent".into());}
                let remaining=budget.fragment_work.checked_sub(observed.get()).ok_or("E_LIMIT: original expression renderer work")?;
                let mut meter=crate::owned_inference::Budget::new(u64::try_from(budget.decoded_bytes-bytes)?,remaining);
                let result=(||->Result<()>{
                    for (target,row) in geometry.positions.iter_mut().zip(rows){
                        *target=crate::owned_mechanics::pose_binding::sample_authored_position(
                            row["position"].as_array().ok_or("E_BINDING: actual finite original world expression")?,values,time,path.policy,&mut meter,c)?;
                    }
                    Ok(())
                })();
                admit(meter.work)?;result?;
            }else if let Some(bindings)=coordinate_surface{let values=coordinates.as_deref().ok_or("E_INVARIANT: actual sampled coordinate state")?;
                if bindings.len()!=geometry.positions.len(){return Err("E_SHAPE: actual mechanical surface binding extent".into());}
                for(index,target)in geometry.positions.iter_mut().enumerate(){if index%4096==0{check(c)?;}for axis in 0..3{let value=values[bindings[index][axis]];if value.abs()>f32::MAX as f64{return Err("E_RANGE: actual mechanical surface exceeds display precision range".into());}target[axis]=value as f32;}}
            }else{let(track,time)=surface.ok_or("E_INVARIANT: selected actual surface path")?;
                let lower=track.times.partition_point(|t|*t<=time).saturating_sub(1).min(track.times.len()-1);let upper=(lower+1).min(track.times.len()-1);
                let span=track.times[upper]-track.times[lower];let u=if span>0.{((time-track.times[lower])/span).clamp(0.,1.)}else{0.};
                for(index,target)in geometry.positions.iter_mut().enumerate(){if index%4096==0{check(c)?;}
                    *target=track.sample(lower,upper,u,span,index);
                    if target.iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: retained surface interpolation overflow".into());}
                }
            }
            let normals=geometry.normals.get_or_insert_with(||vec![[0.;3];geometry.positions.len()]);normals.fill([0.;3]);
            for(index,triangle)in geometry.triangles.iter().enumerate(){if index%4096==0{check(c)?;}
                let[a,b,d]=triangle.map(|i|i as usize);let face=cross(sub(geometry.positions[b],geometry.positions[a]),sub(geometry.positions[d],geometry.positions[a]));
                if face.iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: retained surface normal overflow".into());}
                for vertex in [a,b,d]{normals[vertex]=add(normals[vertex],face);if normals[vertex].iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: retained surface normal accumulation overflow".into());}}
            }
            // Degenerate triangles contribute no lighting; actual triangle UVs
            // supply tangent directions for normal-mapped material sampling.
            if normals.iter().any(|n|dot(*n,*n)<=1e-20){geometry.normals=None;}else{for normal in normals{*normal=norm(*normal);}}
            geometry.tangents=None;geometry.deformation=Deformation::default();instance.geometry=Arc::new(geometry);instance.world=IDENTITY;instance.normal=normal_matrix(IDENTITY)?;
        }
        else if !has_deformation{instance.world=world[instance.node];instance.normal=normal_matrix(instance.world)?;}
        else{
            bytes=bytes.checked_add(source.positions.len()*(12+source.normals.as_ref().map_or(0,|_|12)+source.tangents.as_ref().map_or(0,|_|16)+source.colors.as_ref().map_or(0,|_|16)+source.uvs.len()*8)+source.triangles.len()*12+source.deformation.bytes())
                .filter(|n|*n<=budget.decoded_bytes).ok_or("E_LIMIT: posed geometry memory")?;
            let mut geometry=(**source).clone();
            if geometry.deformation.morphs.len()!=node.weights.len(){return Err("E_INTEGRITY: mesh and morph weight count".into());}
            let skin=node.skin.map(|i|rig.skins.get(i).ok_or("E_INTEGRITY: skin index")).transpose()?;
            let matrices=skin.map(|skin|skin.joints.iter().zip(&skin.inverse).map(|(node,inverse)|matmul(world[*node],*inverse)).collect::<Vec<_>>());
            if skin.is_some()&&geometry.deformation.influences.is_empty(){return Err("E_INTEGRITY: skinned surface without influences".into());}
            for i in 0..geometry.positions.len(){
                if i%1024==0{check(c)?;}let mut p=geometry.positions[i];let mut normal=geometry.normals.as_ref().map(|v|v[i]);let mut tangent=geometry.tangents.as_ref().map(|v|[v[i][0],v[i][1],v[i][2]]);
                for ((position_delta,normal_delta,tangent_delta),weight) in geometry.deformation.morphs.iter().zip(&node.weights){
                    if let Some(delta)=position_delta{p=add(p,mul(delta[i],*weight));}
                    if let (Some(n),Some(delta))=(&mut normal,normal_delta){*n=add(*n,mul(delta[i],*weight));}
                    if let (Some(t),Some(delta))=(&mut tangent,tangent_delta){*t=add(*t,mul(delta[i],*weight));}
                }
                let matrix=if let Some(matrices)=&matrices{
                    let mut sum=[[0.;4];4];let mut total=0.;
                    for(joints,weights)in &geometry.deformation.influences{for k in 0..4{let weight=weights[i][k];if weight==0.{continue;}
                        let matrix=matrices.get(joints[i][k] as usize).ok_or("E_INTEGRITY: joint palette index")?;
                        for column in 0..4{for row in 0..4{sum[column][row]+=matrix[column][row]*weight;}}total+=weight;
                    }}if total<=0.||!total.is_finite(){return Err("E_INTEGRITY: zero skin weight".into());}
                    for column in &mut sum{for entry in column{*entry/=total;}}sum
                }else{world[instance.node]};
                geometry.positions[i]=position(matrix,p);
                if let Some(n)=normal{geometry.normals.as_mut().ok_or("E_INTEGRITY: normal target")?[i]=transformed_normal(normal_matrix(matrix)?,n);}
                if let Some(t)=tangent{
                    // The authored tangent xyz and its orientation are one
                    // material frame. Baking the actual world transform
                    // into vertices resets instance.world to identity below;
                    // retain its determinant sign in tangent.w exactly once.
                    let orientation=affine_orientation(matrix);
                    if !orientation.is_finite()||orientation.abs()<1e-20{
                        return Err("E_MATERIALIZATION: singular posed tangent frame".into());
                    }
                    let t=norm(direction(matrix,t));
                    let target=&mut geometry.tangents.as_mut().ok_or("E_INTEGRITY: tangent target")?[i];
                    target[..3].copy_from_slice(&t);target[3]*=orientation.signum();
                }
            }
            geometry.deformation=Deformation::default();instance.geometry=Arc::new(geometry);instance.world=IDENTITY;instance.normal=normal_matrix(IDENTITY)?;
        }
        for (i,p) in instance.geometry.positions.iter().enumerate(){if i%4096==0{check(c)?;}let p=position(instance.world,*p);
            if p.iter().any(|n|!n.is_finite()){return Err("E_MATERIALIZATION: posed vertex overflow".into());}
            for k in 0..3{bounds[0][k]=bounds[0][k].min(p[k]);bounds[1][k]=bounds[1][k].max(p[k]);}
        }
    }
    // Keep the inspection camera in the original coordinate frame. Recentring
    // on every evaluated bound would make a translated subject appear still.
    result.description["decodedLiveBytes"]=json!(bytes);result.description["evaluatedBounds"]=json!(bounds);result.description["evaluatedTime"]=json!(view.time);result.description["evaluatedAnimation"]=json!(view.animation);Ok(result)
}

#[cfg(test)]
mod glb_rig_accounting {
    use super::*;
    #[test]
    fn cubic_pose_preserves_held_coordinates_without_rest_offset_cancellation()->Result<()>{
        let times=[0.37f32,1.91f32];let held=[1.234567f32,1024567.,-0.000123456];
        let values=[0.,0.,0.,held[0],held[1],held[2],0.,0.,0.,0.,0.,0.,held[0],held[1],held[2],0.,0.,0.];
        for k in 0..=1000{let t=f64::from(times[0])+(f64::from(times[1])-f64::from(times[0]))*k as f64/1000.;let actual=sample_portable_cubic_pose(&times,&values,3,false,t)?;
            assert!(actual.iter().zip(held).all(|(&x,z)|x.to_bits()==z.to_bits()));}
        Ok(())
    }
    #[test]
    fn cubic_pose_matches_independent_bernstein_offset_and_tangent_reference()->Result<()>{
        let times=[0.37f32,1.91f32];let span=f64::from(times[1])-f64::from(times[0]);
        let a=[1.234567f32,1024567.,-0.000123456];let z=[1.222222f32,1024567.25,-0.000120456];let m=[0.037f32,-0.1,0.000002];let n=[-0.019f32,0.07,-0.000001];
        let values=[0.,0.,0.,a[0],a[1],a[2],m[0],m[1],m[2],n[0],n[1],n[2],z[0],z[1],z[2],0.,0.,0.];
        for k in 0..=1000{let t=f64::from(times[0])+span*k as f64/1000.;let u=((t-f64::from(times[0]))/span).clamp(0.,1.);let p=1.-u;
            let expected=std::array::from_fn::<_,3,_>(|i|(f64::from(a[i])*p*p*p+3.*(f64::from(a[i])+span*f64::from(m[i])/3.)*p*p*u+3.*(f64::from(z[i])-span*f64::from(n[i])/3.)*p*u*u+f64::from(z[i])*u*u*u)as f32);
            let actual=sample_portable_cubic_pose(&times,&values,3,false,t)?;assert!(actual.iter().zip(expected).all(|(&x,z)|x.to_bits()==z.to_bits()));
        }Ok(())
    }
    #[test]
    fn cubic_final_surface_samples_separate_original_incoming_and_outgoing_tangents(){
        let track=SurfaceTrack{node:0,primitive:0,times:vec![0.,1.,2.],positions:vec![vec![[0.;3]];3],
            interpolation:Interpolation::Cubic,velocities:vec![vec![[0.;3]],vec![[2.,0.,0.]],vec![[0.;3]]],
            outgoing:vec![None,Some(vec![[-4.,0.,0.]]),None]};
        assert_eq!(track.sample(0,1,0.5,1.,0),[-0.25,0.,0.]);
        assert_eq!(track.sample(1,2,0.5,1.,0),[-0.5,0.,0.]);
        assert_eq!(track.sample(2,2,0.,0.,0),[0.;3]);
    }

    #[test]
    fn native_posed_surface_keeps_the_owned_normal_map_handedness_after_world_bake()->Result<()>{
        let cancel=AtomicBool::new(false);let budget=RenderBudget::default();
        let authored=json!({"components":[{
            "id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "tangents":[[1.,0.,0.,1.],[1.,0.,0.,1.],[1.,0.,0.,1.]],
            "uvs":[[0.,0.],[1.,0.],[0.,1.]],"material":0,
            "nodeTransform":{"schema":"asterion.native-component-trs/1","scale":[-1.,1.,1.]},
            "morphTargets":[{"positions":[[0.,0.,0.],[0.,0.,0.],[0.,0.,0.]]}],"morphWeights":[0.]
        }],"materials":[{"doubleSided":true,"normalTexture":{"shape":[1,1,4],"values":[128,192,238,255]}}]});
        let asset=NativeAsset::from_mesh(&authored,Value::Null,&budget,&cancel)?;
        let frame=evaluate(&asset.asset,&NativeView::from_value(&json!({}))?,&budget,&cancel,&Cell::new(0))?;
        let visible=&frame.instances[0];
        assert_eq!(visible.world,IDENTITY);
        assert!(frame.materials[visible.face_material(0)].normal_texture.is_some());
        assert_eq!(visible.geometry.positions[1],[-1.,0.,0.]);
        assert_eq!(visible.geometry.tangents.as_deref(),Some([[-1.,0.,0.,-1.];3].as_slice()));
        Ok(())
    }

    #[test]
    fn malformed_second_native_key_keeps_prior_clock_and_key_work()->Result<()>{
        let authored=json!({"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
            "times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1},{"numerator":2,"denominator":1}],
            "duration":{"numerator":2,"denominator":1},
            "channels":[{"target":{"kind":"joint","id":"root"},"path":"translation","samples":[[0,0,0],[1,null,0],[2,0,0]]}]});
        let nodes=[Node{matrix:None,translation:[0.;3],rotation:[0.,0.,0.,1.],scale:[1.;3],weights:Vec::new(),skin:None,parent:None}];
        let names=BTreeMap::from([("root",0)]);
        let observed=Cell::new(0u64);let cancel=AtomicBool::new(false);let mut bytes=0;
        let result=native_timeline(&authored,&Value::Null,&[],&[],&[],false,&[],&names,0,&nodes,&mut bytes,1<<20,&cancel,&|units|{
            observed.set(observed.get()+units);Ok(())
        });
        assert!(result.err().ok_or("malformed key produced an animation")?.to_string().contains("finite retained channel scalar"));
        assert_eq!(observed.get(),3*16+16+128+3+2*3*32);
        Ok(())
    }
    #[test]
    fn denied_output_accessor_keeps_the_completed_time_accessor_and_never_promotes_a_rig()->Result<()>{
        let document=gltf::Gltf::from_slice(br#"{
            "asset":{"version":"2.0"},"buffers":[{"byteLength":32}],
            "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":8},{"buffer":0,"byteOffset":8,"byteLength":24}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":2,"type":"SCALAR","min":[0],"max":[1]},
                         {"bufferView":1,"componentType":5126,"count":2,"type":"VEC3"}],
            "nodes":[{}],"animations":[{"samplers":[{"input":0,"output":1}],
                                      "channels":[{"sampler":0,"target":{"node":0,"path":"translation"}}]}]
        }"#)?;
        let blob=[0f32,1.,0.,0.,0.,1.,0.,0.].into_iter().flat_map(f32::to_le_bytes).collect::<Vec<_>>();
        let mut limits=RenderBudget::default();
        limits.fragment_work=128+512+512+128+(2*4*16+128);
        let observed=Cell::new(23);let stop=AtomicBool::new(false);
        let outcome=Rig::load(&document.document,&blob,&limits,1<<20,&stop,&observed);
        assert!(outcome.err().ok_or("denied output sampler promoted a rig")?.to_string().contains("GLB rig construction work"));
        assert_eq!(observed.get(),23+limits.fragment_work);
        limits.fragment_work+=2*12*16+128;
        let observed=Cell::new(23);
        let rig=Rig::load(&document.document,&blob,&limits,1<<20,&stop,&observed)?;
        assert_eq!(rig.animations[0].channels[0].values.len(),6);
        assert_eq!(observed.get(),23+limits.fragment_work);
        Ok(())
    }
}

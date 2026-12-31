//! Local rotations over the exact, root-first E03 palette. This is E04's
//! existing ordered projection: a triangle is skinned before the object pose,
//! support test, clipping, depth and perspective-correct texture sampling.
use super::*;
use sha2::Digest as _;
#[path="native_animation_clip.rs"]pub(crate) mod clip;
#[path="native_animation_shape.rs"]mod shape;
#[path="native_animation_shape_clock.rs"]pub(super) mod shape_clock;

type Vec3=[f64;3];
const ZERO:Vec3=[0.;3];
const ID:[Vec3;3]=[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];

fn need(ok:bool)->Result<()>{
    if ok{Ok(())}else{Err("E_BINDING: E04 requires the ordered direct E03 palette and exact shot keys".into())}
}
fn count(row:&Value)->Result<usize>{
    let n=positive(&row["joints"])?;
    need(n<=65536)?;
    Ok(n)
}
pub(super) fn layout(placement:&Value)->Result<(usize,usize)>{
    let Some(row)=placement.get("skin")else{return Ok((FACE,0))};
    let n=count(row)?;
    let k=row["keys"].as_array().ok_or("E_TYPE: E04 joint keys")?.len();
    let m=match row.get("morph"){
        Some(v)=>v["keys"].as_array().ok_or("E_TYPE: E04 blend keys")?.len(),None=>0,
    };
    let mut extra=0usize;
    if let Some(value)=row.get("additionalMorphs"){
        for shape in value.as_array().ok_or("E_TYPE: independent E04 shape roster")?{
            extra=extra.checked_add(shape["keys"].as_array().ok_or("E_TYPE: independent E04 shape keys")?.len()).ok_or("E_LIMIT: independent E04 shapes")?;
        }
    }
    let room=k.checked_add(m).and_then(|v|v.checked_add(extra)).and_then(|v|v.checked_mul(1024)).and_then(|v|v.checked_add(n*2048))
        .ok_or("E_LIMIT: E04 pose page")?;
    Ok((3*(20+n*4),room))
}

#[derive(Clone,Copy)]
struct Key{frame:usize,angles:Vec3}
struct Joint{
    parent:Option<usize>,offset:Vec3,inverse:Vec3,keys:Vec<Key>,
}
impl Joint{
    fn sample(&self,frame:usize,smooth:bool)->Vec3{
        let next=self.keys.partition_point(|key|key.frame<=frame);
        let a=if next==0{Key{frame:0,angles:ZERO}}else{self.keys[next-1]};
        let Some(z)=self.keys.get(next)else{return a.angles};
        let t=(frame-a.frame)as f64/(z.frame-a.frame)as f64;
        let v=if smooth{t*t*(3.-2.*t)}else{t};
        std::array::from_fn(|i|a.angles[i]*(1.-v)+z.angles[i]*v)
    }
}

#[derive(Clone,Copy)]
struct Matrix{axes:[Vec3;3],origin:Vec3}
impl Matrix{
    fn vector(&self,p:Vec3)->Vec3{
        std::array::from_fn(|i|self.axes[0][i]*p[0]+self.axes[1][i]*p[1]+self.axes[2][i]*p[2])
    }
    fn point(&self,p:Vec3)->Vec3{
        let delta=self.vector(p);
        std::array::from_fn(|i|delta[i]+self.origin[i])
    }
    // right-handed glTF object space. Apply X, then Y, then Z in the
    // parent's basis. The skin inverse is never applied to a child joint.
    fn compose(&self,local:Vec3,[x,y,z]:Vec3)->Self{
        let [cx,sx]=turn(x);let [cy,sy]=turn(y);let [cz,sz]=turn(z);
        let axes=ID.map(|[a,b,c]|{
            let (b,c)=(b*cx-c*sx,b*sx+c*cx);
            let (a,c)=(a*cy+c*sy,c*cy-a*sy);
            self.vector([a*cz-b*sz,a*sz+b*cz,c])
        });
        Self{axes,origin:self.point(local)}
    }
}
pub(super) struct Rig{bones:Vec<Joint>,smooth:bool,tint:[f64;4],alpha:bool,channels:[[u8;256];3],morph:Option<shape::Shape>,additional:Vec<shape::Shape>}
pub(super) struct Pose{matrix:Vec<Matrix>,tint:[f64;4],alpha:bool,channels:[[u8;256];3],morph:Option<shape::Blend>,additional:Vec<shape::Blend>}

impl Rig{
    pub(super) fn read(row:&Value,total:usize,b:&mut Budget<'_>)->Result<Self>{
        let n=count(row)?;
        let data=unpack(row,n*38,b)?;
        let smooth=row["smooth"].as_bool().ok_or("E_TYPE: joint interpolation")?;
        let alpha=row["blend"].as_bool().ok_or("E_TYPE: direct material coverage")?;
        let tint=vecn::<4>(&row["baseColor"])?;
        let morph=row.get("morph").map(|v|shape::Shape::read(v,total,b)).transpose()?;
        let additional=row.get("additionalMorphs").map(|value|->Result<Vec<shape::Shape>>{
            let rows=value.as_array().ok_or("E_TYPE: independent E04 shapes")?;
            if rows.is_empty(){return Err("E_TYPE: empty independent E04 shape roster".into());}
            let mut result=Vec::<shape::Shape>::new();
            for entry in rows{
                if entry.get("response").is_some(){return Err("E_SCOPE: additional shape cue-energy response is not admitted".into());}
                let candidate=shape::Shape::read(entry,total,b)?;
                // Independent speech actors must have measured disjoint
                // rest influence, not just distinct author labels.
                b.charge((result.len()as u64+1).checked_mul(64).ok_or("E_LIMIT: independent shape overlap work")?,0)?;b.check()?;
                if morph.as_ref().is_some_and(|p|!p.brush.disjoint(&candidate.brush))||
                    result.iter().any(|p|!p.brush.disjoint(&candidate.brush)){
                    return Err("E_BINDING: independent shape supports overlap; select distinct non-overlapping actor regions".into());
                }
                result.push(candidate);
            }
            Ok(result)
        }).transpose()?.unwrap_or_default();
        let schema=if !additional.is_empty(){"e04.pivot-poses/4"}else if row["morph"].get("response").is_some(){"e04.pivot-poses/3"}
            else if morph.is_some(){"e04.pivot-poses/2"}else{"e04.pivot-poses/1"};
        need(row["schema"]==schema&&row["paletteSha256"]==row["sha256"]&&
            tint.iter().all(|v|(0.0..=1.0).contains(v))&&(alpha||tint[3]==1.))?;
        let mut rest:Vec<Vec3>=Vec::with_capacity(n);
        let mut bones=Vec::with_capacity(n);
        for (i,entry) in data.chunks_exact(38).enumerate(){
            b.charge(384,0)?;if i%64==0{b.check()?;}
            let parent=usize::from(u16::from_le_bytes(entry[..2].try_into()?)).checked_sub(1);
            need(parent.is_none()==(i==0)&&parent.is_none_or(|k|k<i))?;
            let base=parent.map_or(ZERO,|p|rest[p]);
            let mut offset=ZERO;let mut inverse=ZERO;let mut world=ZERO;
            for d in 0..3{
                offset[d]=f64::from_le_bytes(entry[2+d*8..10+d*8].try_into()?);
                inverse[d]=f32::from_le_bytes(entry[26+d*4..30+d*4].try_into()?)as f64;
                world[d]=base[d]+offset[d];
                need(world[d].is_finite()&&(world[d]+inverse[d]).abs()<=2e-4)?;
            }
            rest.push(world);
            bones.push(Joint{parent,offset,inverse,keys:Vec::new()});
        }
        let mut previous:Option<(usize,usize)>=None;
        for tuple in row["keys"].as_array().ok_or("E_TYPE: E04 joint keys")?{
            b.charge(128,0)?;b.check()?;
            let key=tuple.as_array().filter(|a|a.len()==5).ok_or("E_TYPE: E04 joint angles")?;
            let joint=usize::try_from(key[0].as_u64().ok_or("E_TYPE: indexed joint")?)?;
            let frame=usize::try_from(key[1].as_u64().ok_or("E_TYPE: exact joint sample")?)?;
            need(joint<n&&frame<total&&previous.is_none_or(|prior|prior<(joint,frame)))?;
            let angles=[finite(&key[2])?,finite(&key[3])?,finite(&key[4])?];
            let bone=&mut bones[joint];bone.keys.push(Key{frame,angles});
            previous=Some((joint,frame));
        }
        b.charge(768*512,0)?;
        let channels=std::array::from_fn(|d|std::array::from_fn(|i|{
            let s=i as f64/255.;
            let linear=if s<=0.04045{s/12.92}else{libm::pow((s+0.055)/1.055,2.4)};
            let q=linear*tint[d];
            let out=if q<=0.0031308{12.92*q}else{1.055*libm::pow(q,1./2.4)-0.055};
            (out*255.).round()as u8
        }));
        Ok(Self{bones,smooth,tint,alpha,channels,morph,additional})
    }
    pub(super) fn at(&self,frame:usize,clock:Option<&shape_clock::Window>,b:&mut Budget<'_>)->Result<Pose>{
        let root=Matrix{axes:ID,origin:ZERO};
        let mut matrix:Vec<Matrix>=Vec::with_capacity(self.bones.len());
        for (i,bone) in self.bones.iter().enumerate(){
            b.charge(1024,0)?;if i%64==0{b.check()?;}
            let inherited=bone.parent.map_or(root,|k|matrix[k]);
            matrix.push(inherited.compose(bone.offset,bone.sample(frame,self.smooth)));
        }
        for (i,(m,joint)) in matrix.iter_mut().zip(&self.bones).enumerate(){
            if i%64==0{b.check()?;}
            m.origin=m.point(joint.inverse);
            need(m.origin.iter().chain(m.axes.iter().flatten()).all(|x|x.is_finite()))?;
        }
        let mut morph=self.morph.as_ref().map(|shape|shape::Blend{brush:shape.brush,weight:shape.sample(frame,self.smooth)});
        if let (Some(value),Some(clock))=(&mut morph,clock){
            value.weight=clock.apply(frame,value.weight)?;
        }
        let additional=self.additional.iter().map(|shape|shape::Blend{brush:shape.brush,weight:shape.sample(frame,self.smooth)}).collect();
        Ok(Pose{matrix,tint:self.tint,alpha:self.alpha,channels:self.channels,morph,additional})
    }
}

impl Pose{
    pub(super) fn additional_weight(&self,index:usize)->Result<f32>{
        Ok(self.additional.get(index).ok_or("E_BINDING: additional mapped E04 shape")?.weight)
    }
    pub(super) fn stride(&self)->usize{20+self.matrix.len()*4}
    pub(super) fn witness(&self,frame:usize,h:&mut Sha256,b:&mut Budget<'_>)->Result<()>{
        h.update((frame as u64).to_le_bytes());
        if let Some(morph)=self.morph{b.charge(1024,0)?;morph.witness(h);}
        for morph in &self.additional{b.charge(1024,0)?;morph.witness(h);}
        for (i,m) in self.matrix.iter().enumerate(){
            if i%64==0{b.check()?;}
            b.charge(512,0)?;
            for x in m.origin.iter().chain(m.axes.iter().flatten()){h.update(x.to_le_bytes());}
        }
        Ok(())
    }
    pub(super) fn deform(&self,vertex:Vec3,weights:&[u8],b:&mut Budget<'_>)->Result<Vec3>{
        need(weights.len()==4*self.matrix.len())?;
        let original=vertex;
        let mut vertex=if let Some(shape)=self.morph{b.charge(512,0)?;shape.apply(original)?}else{original};
        for shape in &self.additional{
            b.charge(512,0)?;let posed=shape.apply(original)?;
            if posed!=original{need(vertex==original)?;vertex=posed;}
        }
        let mut position=ZERO;
        let mut total=0.;
        for (i,(matrix,raw)) in self.matrix.iter().zip(weights.chunks_exact(4)).enumerate(){
            if i%64==0{b.check()?;}
            b.charge(128,0)?;
            let weight=f32::from_le_bytes(raw.try_into()?)as f64;
            need((0.0..=1.0).contains(&weight))?;
            if weight==0.{continue}
            let point=matrix.point(vertex);
            for d in 0..3{position[d]+=weight*point[d];}
            total+=weight;
        }
        need((total-1.).abs()<=1e-5)?;
        Ok(position.map(|v|v/total))
    }

    // Declared unlit display path. Use an ordered four-by-four coverage
    // mask for partial BLEND alpha so a rejected sample never hides a
    // surface behind it. Not a new relighting model or glTF engine.
    pub(super) fn color(&self,mut color:[u8;4],x:usize,y:usize)->Option<[u8;4]>{
        const DITHER:[u8;16]=[0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5];
        let threshold=(DITHER[(y%4)*4+x%4]as f64+0.5)/16.;
        if self.alpha&&color[3]as f64*self.tint[3]<threshold*255.{return None}
        for (v,table) in color[..3].iter_mut().zip(&self.channels){*v=table[*v as usize];}
        color[3]=255;Some(color)
    }
}

#[cfg(test)]
mod tests{
    #[test]
    fn explicit_quarter_and_three_quarter_phase_keys_emit_different_actual_joint_transforms()->Result<()>{
        use std::sync::atomic::AtomicBool;
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(crate::operative::Limits{work:1_000_000,..Default::default()},&cancel);
        let rig=|frame|Rig{bones:vec![
            Joint{parent:None,offset:ZERO,inverse:ZERO,keys:vec![]},
            Joint{parent:Some(0),offset:ZERO,inverse:ZERO,keys:vec![Key{frame,angles:[0.,0.,90.]}]},
            Joint{parent:Some(0),offset:[2.,0.,0.],inverse:[-2.,0.,0.],keys:vec![Key{frame:3,angles:[10.,0.,0.]}]}
        ],smooth:false,tint:[1.;4],alpha:false,channels:[[0;256];3],morph:None,additional:Vec::new()};
        let early=rig(2);let late=rig(6);
        let weights=[0f32,1.,0.].into_iter().flat_map(f32::to_le_bytes).collect::<Vec<_>>();
        let a=early.at(2,None,&mut budget)?;let z=late.at(2,None,&mut budget)?;
        let first=a.deform([1.,0.,0.],&weights,&mut budget)?;let second=z.deform([1.,0.,0.],&weights,&mut budget)?;
        assert!(first[0].abs()<1e-12&&(first[1]-1.).abs()<1e-12);
        assert!((second[0]-3f64.sqrt()/2.).abs()<1e-12&&(second[1]-0.5).abs()<1e-12);
        assert_eq!(a.matrix[2].axes,z.matrix[2].axes);assert_eq!(a.matrix[2].origin,z.matrix[2].origin);
        let end=late.at(6,None,&mut budget)?.deform([1.,0.,0.],&weights,&mut budget)?;assert_eq!(end,first);Ok(())
    }

    use super::*;
    #[test] fn descendants_rotate_about_their_parent_not_the_origin(){
        let id=Matrix{axes:ID,origin:ZERO};
        let parent=id.compose([2.,0.,0.],[0.,0.,90.]);
        let child=parent.compose([1.,0.,0.],ZERO);
        let mut skin=child;
        skin.origin=child.point([-3.,0.,0.]);
        let moving=skin.point([4.,0.,0.]);
        let fixed=[4.,0.,0.];
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let pose=Pose{matrix:vec![id,skin],tint:[1.;4],alpha:false,channels:[[0;256];3],morph:None,additional:Vec::new()};
        let weights=[0.25_f32,0.75].into_iter().flat_map(f32::to_le_bytes).collect::<Vec<_>>();
        let blended=pose.deform(fixed,&weights,&mut b).unwrap();
        assert!((moving[0]-2.).abs()<1e-10&&(moving[1]-2.).abs()<1e-10);
        assert!((blended[0]-2.5).abs()<1e-10&&(blended[1]-1.5).abs()<1e-10);
        assert!(pose.deform(fixed,&weights[..4],&mut b).is_err());
        assert!(pose.deform(fixed,&[0;8],&mut b).is_err());
    }
    #[test]fn two_independent_actor_shapes_share_one_actual_pose_and_do_not_deform_the_other_mouth()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let a=shape::Shape::read(&json!({"schema":"e04.rest-sculpt/1","vertex":0,"vertices":4,"rest":[0.,0.,0.],"span":4.,"radius":0.1,
            "offset":[0.,0.2,0.],"keys":[[0,1.],[1,0.]]}),2,&mut b)?;
        let z=shape::Shape::read(&json!({"schema":"e04.rest-sculpt/1","vertex":1,"vertices":4,"rest":[3.,0.,0.],"span":4.,"radius":0.1,
            "offset":[0.,0.2,0.],"keys":[[0,0.],[1,1.]]}),2,&mut b)?;
        assert!(a.brush.disjoint(&z.brush));
        let rig=Rig{bones:vec![Joint{parent:None,offset:ZERO,inverse:ZERO,keys:vec![]}],smooth:false,
            tint:[1.;4],alpha:false,channels:[[0;256];3],morph:Some(a),additional:vec![z]};
        let weights=1f32.to_le_bytes();let p=rig.at(0,None,&mut b)?;let q=rig.at(1,None,&mut b)?;
        assert!(p.deform(ZERO,&weights,&mut b)?[1]>0.);
        assert_eq!(p.deform([3.,0.,0.],&weights,&mut b)?,[3.,0.,0.]);
        assert_eq!(q.deform(ZERO,&weights,&mut b)?,ZERO);
        assert!(q.deform([3.,0.,0.],&weights,&mut b)?[1]>0.);
        assert_eq!(p.additional_weight(0)?,0.);assert_eq!(q.additional_weight(0)?,1.);
        Ok(())
    }
    #[test]fn implicit_rest_and_held_tail_are_independent_of_window_boundaries(){
        let bone=Joint{parent:None,offset:ZERO,inverse:ZERO,keys:vec![
            Key{frame:4,angles:[0.,0.,80.]},Key{frame:8,angles:[0.,0.,-40.]}]};
        assert_eq!(bone.sample(0,true),ZERO);
        assert_eq!(bone.sample(1,true)[2],12.5);
        assert_eq!(bone.sample(6,false)[2],20.);
        assert_eq!(bone.sample(19,true)[2],-40.);
    }
}

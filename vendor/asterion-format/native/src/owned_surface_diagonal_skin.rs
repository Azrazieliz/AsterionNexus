//! Common affine skin effect for independently weighted diagonal corners.
//! The admitted joints are co-driven siblings. Their distinct bind pivots
//! may cancel exactly against authored translation controls. A shared
//! ancestor chain cannot collapse the common linear map if all of its
//! actual local TRS paths remain invertible.
use super::morph_path::{compare_reopened,Track};
use crate::{native_geometry::{exact_affine_enclosure,orientation_3d},owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::Value;
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_surface_diagonal_relative_skin.rs"]mod relative;
#[path="owned_surface_diagonal_shading.rs"]mod shading;
#[path="owned_surface_diagonal_rotation.rs"]mod rotating;
#[path="owned_surface_diagonal_uniform_skin.rs"]mod uniform;

type Vec3=[f64;3];
type Matrix=[[f64;4];4];
fn rows(value:&Value)->Result<&[Value]>{Ok(value.as_array().ok_or("E_BINDING: actual diagonal skin array")?)}
fn finite(value:&Value)->Result<f64>{super::exact_scalar(value)}
fn count(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_BINDING: exact diagonal skin ordinal")?)?)}
fn coords<const N:usize>(value:&Value)->Result<[f64;N]>{
    let source=rows(value)?;if source.len()!=N{return Err("E_BINDING: exact actual diagonal skin vector width".into());}
    let mut result=[0.;N];for (v,w) in result.iter_mut().zip(source){*v=finite(w)?;}Ok(result)
}

type Palette=[BTreeMap<usize,f64>;4];
fn add_support(row:&mut BTreeMap<usize,f64>,joint:&Value,weight:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(32,c)?;
    let id=count(joint)?;let w=finite(weight)?;
    if !(0. ..=1.).contains(&w){return Err("E_BINDING: nonnegative actual diagonal skin partition".into());}
    if w!=0.{
        b.reserve(96)?;
        if row.insert(id,w).is_some(){return Err("E_BINDING: duplicate positive actual diagonal skin joint".into());}
    }
    Ok(())
}
fn native_palette(part:&Value,quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<Palette>{
    let ids=rows(&part["joint_indices"])?;let weights=rows(&part["weights"])?;
    if ids.len()!=weights.len()||ids.len()!=rows(&part["vertices"])?.len(){
        return Err("E_BINDING: complete original diagonal skin vertex support".into());
    }
    let mut result:[BTreeMap<usize,f64>;4]=std::array::from_fn(|_|BTreeMap::new());
    for (out,v) in result.iter_mut().zip(quad){
        let j=rows(&ids[v])?;let w=rows(&weights[v])?;
        if j.len()!=w.len(){return Err("E_BINDING: exact original diagonal skin palette incidence".into());}
        for (j,w) in j.iter().zip(w){add_support(out,j,w,b,c)?;}
    }
    Ok(result)
}
fn actual_palette(part:&Value,quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<Palette>{
    let j=part["jointSets"].as_object().filter(|o|!o.is_empty()).ok_or("E_EXPORT: actual decoded diagonal joint sets")?;
    let w=part["weightSets"].as_object().ok_or("E_EXPORT: actual decoded diagonal weight sets")?;
    if j.len()!=w.len(){return Err("E_EXPORT: actual decoded diagonal skin sets disagree".into());}
    let n=rows(&part["vertices"])?.len();
    let mut out:[BTreeMap<usize,f64>;4]=std::array::from_fn(|_|BTreeMap::new());
    for (name,set) in j{
        let ids=rows(set)?;let weights=rows(w.get(name).ok_or("E_EXPORT: actual corresponding skin weight set")?)?;
        if ids.len()!=n||weights.len()!=n{return Err("E_EXPORT: actual decoded skin vertex incidence".into());}
        for (out,v) in out.iter_mut().zip(quad){
            let j=rows(&ids[v])?;let w=rows(&weights[v])?;
            if j.len()!=4||w.len()!=4{return Err("E_EXPORT: decoded diagonal skin accessor width".into());}
            for (j,w) in j.iter().zip(w){add_support(out,j,w,b,c)?;}
        }
    }
    Ok(out)
}

/// The decoded field proof is about the same actual source. A loose export
/// tolerance for arbitrary assets cannot substitute a different protected
/// skin law even if the altered law also has nonzero rank.
pub(crate) fn bind_wire_palette(native:&Value,decoded:&Value,quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let source=native_palette(native,quad,b,c)?;
        let observed=actual_palette(decoded,quad,b,c)?;
        for (original,actual) in source.iter().zip(&observed){
            if original.len()!=actual.len(){return Err("E_EXPORT: exact protected skin palette incidence changed".into());}
            for ((id,value),(joint,wire)) in original.iter().zip(actual){
                b.charge(16,c)?;
                if id!=joint||f64::from(*value as f32)!=*wire{
                    return Err("E_EXPORT: actual protected skin coefficient differs from original binary32 projection".into());
                }
            }
        }
        Ok(())
    })
}

enum Rig<'a>{Native(&'a Value),Decoded{native:&'a Value,glb:&'a Value,ids:&'a [Value],inverses:&'a [Value]}}
struct Joint<'a>{parent:Option<usize>,inverse:Option<Matrix>,translation:Vec3,scale:Vec3,rotation:[f64;4],path:Option<Track<'a>>,rotation_path:Option<Track<'a>>,scale_path:Option<Track<'a>>}

type Paths<'a>=[Option<Track<'a>>;3];
fn path_index(path:&Value,support:bool,rotating:bool)->Option<(usize,usize)>{
    match path.as_str()?{
        "translation"=>Some((0,3)),
        "scale" if !support=>Some((1,3)),
        "rotation" if !support||rotating=>Some((2,4)),
        _=>None,
    }
}
fn native_paths<'a>(asset:&'a Value,id:&Value,support:bool,rotating:bool,b:&mut Budget,c:&AtomicBool)->Result<Paths<'a>>{
    let timeline=&asset["timeline"];
    let mut found=[None,None,None];
    if timeline["channels"].is_null(){return Ok(found);}
    for row in rows(&timeline["channels"])?{
        b.charge(24,c)?;
        if row["target"]["kind"]!="joint"||row["target"]["id"]!=*id{continue;}
        let (slot,width)=path_index(&row["path"],support,rotating)
            .ok_or("E_SCOPE: actual diagonal support joints need translation-only motion")?;
        if found[slot].is_some(){return Err("E_BINDING: duplicate actual diagonal joint property".into());}
        found[slot]=Some(Track::read(row,row.get("times").unwrap_or(&timeline["times"]),true,width,b,c)?);
    }
    Ok(found)
}
fn actual_paths<'a>(glb:&'a Value,node:usize,support:bool,rotating:bool,b:&mut Budget,c:&AtomicBool)->Result<Paths<'a>>{
    let mut found=[None,None,None];
    if glb["animations"].is_null(){return Ok(found);}
    for animation in rows(&glb["animations"])?{
        for row in rows(&animation["channels"])?{
            b.charge(24,c)?;
            if row["target"]["node"].as_u64()!=Some(u64::try_from(node)?){continue;}
            let (slot,width)=path_index(&row["target"]["path"],support,rotating)
                .ok_or("E_EXPORT: actual diagonal joint hierarchy has an unsupported animated property")?;
            if found[slot].is_some(){return Err("E_EXPORT: duplicate actual protected diagonal joint property".into());}
            found[slot]=Some(Track::read(row,&row["times"],false,width,b,c)?);
        }
    }
    Ok(found)
}
fn control<const N:usize>(path:&Track<'_>,k:usize,slot:usize)->Result<[Range;N]>{
    let row=path.sample(k,slot)?;
    let mut result=[Range::exact(0.);N];
    for (out,value) in result.iter_mut().zip(row){*out=Range::exact(finite(value)?);}
    Ok(result)
}
fn cubic<const N:usize>(path:&Track<'_>,k:usize,a:[Range;N],z:[Range;N])->Result<[[Range;N];4]>{
    let dt=path.time(k+1)?.sub(path.time(k)?).div(Range::exact(3.));
    let out=control::<N>(path,k,2)?;let incoming=control::<N>(path,k+1,0)?;
    let x=std::array::from_fn(|i|a[i].add(out[i].mul(dt)));
    let y=std::array::from_fn(|i|z[i].sub(incoming[i].mul(dt)));
    Ok([a,x,y,z])
}
fn certify_common_ancestor(scale:Option<&Track<'_>>,rotation:Option<&Track<'_>>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    use super::morph_path::prove_direction;
    if let Some(scale)=scale{
        let slot=scale.value_slot();let mut a=control::<3>(scale,0,slot)?;
        for k in 0..scale.clock.len(){
            b.charge(48,c)?;
            if a.iter().any(|v|!v.defined||v.low<=0.){
                return Err("E_UNIDENTIFIED: actual common diagonal ancestor scale is not positive at a key".into());
            }
            if k+1==scale.clock.len(){break;}
            let z=control::<3>(scale,k+1,slot)?;
            if scale.mode=="CUBICSPLINE"{
                let controls=cubic(scale,k,a,z)?;
                // Strictly positive endpoint values and no intervening zero
                // prove positivity continuously on each separate scale axis.
                for axis in 0..3{prove_direction(controls.map(|row|[row[axis]]),3,b,c)?;}
            }
            a=z;
        }
    }
    if let Some(rotation)=rotation{
        let slot=rotation.value_slot();let mut a=control::<4>(rotation,0,slot)?;
        for k in 0..rotation.clock.len(){
            b.charge(64,c)?;
            if a.iter().all(|v|v.low==0.){
                return Err("E_UNIDENTIFIED: actual common diagonal ancestor quaternion vanishes at a key".into());
            }
            if k+1==rotation.clock.len(){break;}
            let z=control::<4>(rotation,k+1,slot)?;
            if rotation.mode=="CUBICSPLINE"{
                // glTF CUBICSPLINE normalizes the four-component Hermite
                // curve, not the controls independently. Prove that the
                // actual pre-normalized quaternion never vanishes.
                prove_direction(cubic(rotation,k,a,z)?,3,b,c)?;
            }
            // STEP uses the checked key; LINEAR quaternion interpolation
            // follows the shortest unit arc and cannot pass through zero.
            a=z;
        }
    }
    Ok(())
}
fn matrix(value:&Value,flat:bool)->Result<Matrix>{
    let mut m=[[0.;4];4];
    let row=rows(value)?;
    if flat{
        if row.len()!=16{return Err("E_EXPORT: actual decoded column-major inverse bind".into());}
        for i in 0..4{for j in 0..4{m[i][j]=finite(&row[j*4+i])?;}}
    }else{
        if row.len()!=4{return Err("E_BINDING: actual native row-major inverse bind".into());}
        for i in 0..4{m[i]=coords(&row[i])?;}
    }
    if m[3]!=[0.,0.,0.,1.]{return Err("E_SCOPE: actual affine diagonal inverse bind matrix".into());}
    Ok(m)
}
fn wire_row<const N:usize>(native:[f64;N],actual:[f64;N],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for (a,z) in native.into_iter().zip(actual){
        b.charge(16,c)?;
        let narrowed=f64::from(a as f32);
        if !narrowed.is_finite()||narrowed!=z{
            return Err("E_EXPORT: actual protected static joint or inverse-bind coefficient differs from original binary32 projection".into());
        }
    }
    Ok(())
}
impl<'a> Rig<'a>{
    fn native_value(&self)->&'a Value{match self{Self::Native(a)=>*a,Self::Decoded{native,..}=>*native}}
    fn joint(&self,index:usize,bind:bool,b:&mut Budget,c:&AtomicBool)->Result<Joint<'a>>{
        self.read_joint(index,bind,false,b,c)
    }
    fn read_joint(&self,index:usize,bind:bool,rotating:bool,b:&mut Budget,c:&AtomicBool)->Result<Joint<'a>>{
        self.read_joint_policy(index,bind,rotating,false,b,c)
    }
    fn read_joint_policy(&self,index:usize,bind:bool,rotating:bool,general:bool,b:&mut Budget,c:&AtomicBool)->Result<Joint<'a>>{
        let asset=self.native_value();
        let original=rows(&asset["joints"])?.get(index).ok_or("E_BINDING: actual diagonal skin joint")?;
        if original["id"].as_str().is_none_or(|id|id.is_empty()){return Err("E_BINDING: actual stable diagonal joint identity".into());}
        let parent=if original["parent"].is_null(){None}else{Some(count(&original["parent"])?)};
        if parent.is_some_and(|p|p>=index){return Err("E_BINDING: actual topologically ordered diagonal skin hierarchy".into());}
        let original_path=native_paths(asset,&original["id"],bind&&!general,rotating,b,c)?;
        let (row,inverse,paths)=match self{
            Self::Native(_)=>{
                if !asset["matrixConvention"].is_null()&&asset["matrixConvention"]!="row-major"{
                    return Err("E_BINDING: actual native diagonal skin matrix convention".into());
                }
                (original,if bind{Some(matrix(rows(&asset["inverse_bind_matrices"])?.get(index)
                    .ok_or("E_BINDING: original diagonal inverse bind")?,false)?)}else{None},original_path)
            },
            Self::Decoded{glb,ids,inverses,..}=>{
                let (glb,ids,inverses)=(*glb,*ids,*inverses);
                let node=count(ids.get(index).ok_or("E_EXPORT: actual decoded diagonal joint incidence")?)?;
                let nodes=rows(&glb["nodes"])?;
                let row=nodes.get(node).ok_or("E_EXPORT: actual decoded diagonal joint node")?;
                if count(&row["index"])?!=node||row["name"]!=original["id"]||!row["mesh"].is_null()||
                    !glb["document"]["nodes"][node]["matrix"].is_null(){
                    return Err("E_EXPORT: actual diagonal skin effect needs the original named TRS joint".into());
                }
                let mut actual_parent=None;
                for owner in nodes{
                    let children=rows(&owner["children"])?;
                    b.charge(u64::try_from(children.len())?.checked_add(8).ok_or("E_LIMIT: decoded diagonal joint hierarchy walk")?,c)?;
                    if children.iter().any(|v|v.as_u64()==Some(node as u64))&&actual_parent.replace(count(&owner["index"])?).is_some(){
                        return Err("E_EXPORT: actual decoded diagonal hierarchy is no longer a tree".into());
                    }
                }
                if actual_parent!=parent.map(|i|count(&ids[i])).transpose()?{
                    return Err("E_EXPORT: actual decoded diagonal joint parent changed".into());
                }
                let path=actual_paths(glb,node,bind&&!general,rotating,b,c)?;
                for (native,reopened) in original_path.iter().zip(&path){compare_reopened(native.as_ref(),reopened.as_ref(),b,c)?;}
                wire_row(coords::<3>(&original["translation"])?,coords::<3>(&row["translation"])?,b,c)?;
                wire_row(coords::<3>(&original["scale"])?,coords::<3>(&row["scale"])?,b,c)?;
                wire_row(coords::<4>(&original["rotation"])?,coords::<4>(&row["rotation"])?,b,c)?;
                let inverse=if bind{
                    let actual=matrix(inverses.get(index).ok_or("E_EXPORT: actual diagonal joint inverse bind")?,true)?;
                    let native=matrix(rows(&asset["inverse_bind_matrices"])?.get(index)
                        .ok_or("E_BINDING: original diagonal inverse bind")?,false)?;
                    for (a,z) in native.into_iter().zip(actual){wire_row(a,z,b,c)?;}
                    Some(actual)
                }else{None};
                (row,inverse,path)
            }
        };
        let translation=coords(&row["translation"])?;let scale:Vec3=coords(&row["scale"])?;let rotation:[f64;4]=coords(&row["rotation"])?;
        if scale.iter().any(|x|*x<=0.)||rotation.iter().all(|x|*x==0.)||
            bind&&!rotating&&!general&&([rotation[0],rotation[1],rotation[2]]!=[0.,0.,0.]||rotation[3].abs()!=1.){
            return Err("E_SCOPE: exact common-affine support needs identity sibling rotation and positive fixed local scale".into());
        }
        let [path,scale_track,rotation_track]=paths;
        certify_common_ancestor(scale_track.as_ref(),rotation_track.as_ref(),b,c)?;
        Ok(Joint{parent,inverse,translation,scale,rotation,path,rotation_path:rotation_track,scale_path:scale_track})
    }
}
fn exact(c0:&[f64],v:&[f64],b:&mut Budget,c:&AtomicBool)->Result<bool>{Ok(exact_affine_enclosure(c0,v,0.,b,c)?==[0.,0.])}
fn common_linear(a:&Joint<'_>,z:&Joint<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if a.parent!=z.parent{return Err("E_SCOPE: independently weighted diagonal joints do not travel as siblings".into());}
    let ai=a.inverse.ok_or("E_INVARIANT: actual first diagonal inverse bind")?;
    let zi=z.inverse.ok_or("E_INVARIANT: actual comparison diagonal inverse bind")?;
    for i in 0..3{for j in 0..3{
        if !exact(&[a.scale[i],-z.scale[i]],&[ai[i][j],zi[i][j]],b,c)?{
            return Err("E_UNIDENTIFIED: sibling effective linear maps differ over the diagonal".into());
        }
    }}
    Ok(())
}
// A rotation acts on the left of the common scale/inverse-bind block.
// Identical quaternion curves (including one global antipodal encoding)
// therefore factor out for arbitrary independent sibling translations.
fn same_rotation_law(a:&Joint<'_>,z:&Joint<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let opposite=|a:[f64;4],z:[f64;4]|a==z.map(|x|-x);
    if a.rotation!=z.rotation&&!opposite(a.rotation,z.rotation){
        return Err("E_UNIDENTIFIED: different supporting rest rotations change the interior linear skin map".into());
    }
    let (a,z)=match (&a.rotation_path,&z.rotation_path){
        (None,None)=>return Ok(()),
        (Some(a),Some(z))=> (a,z),
        _=>return Err("E_UNIDENTIFIED: a supporting interior joint does not share the actual angular track".into()),
    };
    if a.mode!=z.mode||a.clock!=z.clock{
        return Err("E_UNIDENTIFIED: different supporting angular clocks change the interior linear skin map".into());
    }
    let first=a.sample(0,a.value_slot())?;
    let last=z.sample(0,z.value_slot())?;
    b.charge(32,c)?;
    let first=[finite(&first[0])?,finite(&first[1])?,finite(&first[2])?,finite(&first[3])?];
    let last=[finite(&last[0])?,finite(&last[1])?,finite(&last[2])?,finite(&last[3])?];
    let sign=if first==last{1.}else if opposite(first,last){-1.}else{
        return Err("E_UNIDENTIFIED: different supporting angular keys change the interior linear skin map".into());
    };
    let slots=if a.mode=="CUBICSPLINE"{3}else{1};
    for k in 0..a.clock.len(){for slot in 0..slots{
        let l=a.sample(k,slot)?;let r=z.sample(k,slot)?;
        b.charge(32,c)?;
        for (x,y) in l.iter().zip(r){
            if finite(x)?!=sign*finite(y)?{
                return Err("E_UNIDENTIFIED: different supporting angular controls change the interior linear skin map".into());
            }
        }
    }}
    Ok(())
}
// Distinct fixed support scales can have the same actual time-varying
// stretch after their inverse-bind matrices. Compare normalized scale
// controls by exact cross products, never division or sampled poses.
fn same_stretch_law(a:&Joint<'_>,z:&Joint<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let (a_path,z_path)=match (&a.scale_path,&z.scale_path){
        (None,None)=>return Ok(()),
        (Some(a),Some(z))=> (a,z),
        _=>return Err("E_UNIDENTIFIED: a supporting interior joint does not share the actual stretch track".into()),
    };
    if a_path.mode!=z_path.mode||a_path.clock!=z_path.clock{
        return Err("E_UNIDENTIFIED: different supporting stretch clocks change the interior linear skin map".into());
    }
    let slots=if a_path.mode=="CUBICSPLINE"{3}else{1};
    for k in 0..a_path.clock.len(){for slot in 0..slots{
        let l=a_path.sample(k,slot)?;let r=z_path.sample(k,slot)?;
        b.charge(32,c)?;
        for axis in 0..3{
            if !exact(&[z.scale[axis],-a.scale[axis]],&[finite(&l[axis])?,finite(&r[axis])?],b,c)?{
                return Err("E_UNIDENTIFIED: different supporting stretch controls change the interior linear skin map".into());
            }
        }
    }}
    Ok(())
}
fn equivalent(a:&Joint<'_>,z:&Joint<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    common_linear(a,z,b,c)?;
    let ai=a.inverse.ok_or("E_INVARIANT: actual first diagonal inverse bind")?;
    let zi=z.inverse.ok_or("E_INVARIANT: actual comparison diagonal inverse bind")?;
    let same_translation=|p:Vec3,q:Vec3,b:&mut Budget|->Result<bool>{
        for i in 0..3{
            if !exact(&[1.,-1.,a.scale[i],-z.scale[i]],&[p[i],q[i],ai[i][3],zi[i][3]],b,c)?{return Ok(false);}
        }
        Ok(true)
    };
    if !same_translation(a.translation,z.translation,b)?{
        return Err("E_UNIDENTIFIED: sibling rest translations and inverse bind pivots do not cancel".into());
    }
    match (&a.path,&z.path){
        (None,None)=>Ok(()),
        (Some(a),Some(z))=>{
            if a.mode!=z.mode||a.clock!=z.clock{return Err("E_SCOPE: co-driven diagonal joints need the same actual interpolation clock".into());}
            let slots=if a.mode=="CUBICSPLINE"{3}else{1};
            for k in 0..a.clock.len(){
                for slot in 0..slots{
                    b.charge(48,c)?;
                    let (p,q)=(a.sample(k,slot)?,z.sample(k,slot)?);
                    if slot==a.value_slot(){
                        let p=[finite(&p[0])?,finite(&p[1])?,finite(&p[2])?];
                        let q=[finite(&q[0])?,finite(&q[1])?,finite(&q[2])?];
                        if !same_translation(p,q,b)?{return Err("E_UNIDENTIFIED: actual diagonal translation key changes the common affine map".into());}
                    }else if p!=q{return Err("E_UNIDENTIFIED: actual diagonal sibling cubic rates differ".into());}
                }
            }
            Ok(())
        },
        _=>Err("E_SCOPE: missing corresponding actual diagonal sibling track".into()),
    }
}
// The renderer divides these nonnegative coefficients by the positive
// total. Match the ordinary encoder's normalized source admission band,
// checking the error outward so native and reopened coefficient arithmetic
// cannot silently admit a malformed palette.
fn admit_partition(weights:&BTreeMap<usize,f64>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        if weights.is_empty(){return Err("E_BINDING: actual nonempty protected skin partition".into());}
        b.reserve(u64::try_from(weights.len())?.checked_mul(112).ok_or("E_LIMIT: exact skin partition")?)?;
        let values=weights.values().copied().collect::<Vec<_>>();
        let [lo,hi]=exact_affine_enclosure(&vec![1.;values.len()],&values,-1.,b,c)?;
        const NORMALIZED_SOURCE_ERROR:f64=1e-5;
        if lo < -NORMALIZED_SOURCE_ERROR||hi>NORMALIZED_SOURCE_ERROR{
            return Err("E_BINDING: actual protected skin partition is outside the ordinary normalization band".into());
        }
        Ok(())
    })
}

fn common_interior_partition(palette:&Palette,b:&mut Budget,c:&AtomicBool)->Result<()>{
    // Each vertex normalizes by its sum. A common raw sum can be
    // unrepresentable in binary64 even though the partition error is small.
    // Prove equality of the exact sums by a single signed accumulation.
    let first=&palette[0];
    admit_partition(first,b,c)?;
    for row in &palette[1..]{
        admit_partition(row,b,c)?;
        b.with_live_scope(|b|{
            let n=first.len().checked_add(row.len()).ok_or("E_LIMIT: exact moving-interior partition extent")?;
            b.reserve(u64::try_from(n)?.checked_mul(24).ok_or("E_LIMIT: exact moving-interior partition")?)?;
            let values=first.values().chain(row.values()).copied().collect::<Vec<_>>();
            let mut signs=vec![-1.;n];signs[..first.len()].fill(1.);
            if !exact(&signs,&values,b,c)?{
                return Err("E_UNIDENTIFIED: grouped or common-linear interior weights need one exact shared native and wire denominator".into());
            }
            Ok(())
        })?;
    }
    Ok(())
}
fn certify_support_law(rig:Rig<'_>,palette:&Palette,allow_relative_translation:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut support=BTreeSet::new();
    if allow_relative_translation{common_interior_partition(palette,b,c)?;}
    for row in palette{
        if !allow_relative_translation{admit_partition(row,b,c)?;}
        b.reserve(u64::try_from(row.len())?.checked_mul(64).ok_or("E_LIMIT: exact protected skin support set")?)?;
        support.extend(row.keys().copied());
    }
    let mut support=support.into_iter();
    let base=rig.read_joint_policy(support.next().ok_or("E_BINDING: nonempty actual diagonal joint support")?,true,allow_relative_translation,allow_relative_translation,b,c)?;
    let inverse=base.inverse.ok_or("E_INVARIANT: actual representative inverse bind")?;
    let a=inverse.map(|row|[row[0],row[1],row[2]]);
    if orientation_3d([[0.;3],a[0],a[1],a[2]],b,c)?==Ordering::Equal{
        return Err("E_UNIDENTIFIED: actual common diagonal inverse linear map is singular".into());
    }
    for id in support{
        let joint=rig.read_joint_policy(id,true,allow_relative_translation,allow_relative_translation,b,c)?;
        if allow_relative_translation{
            common_linear(&base,&joint,b,c)?;
            same_rotation_law(&base,&joint,b,c)?;
            same_stretch_law(&base,&joint,b,c)?;
        }else{equivalent(&base,&joint,b,c)?;}
    }
    let mut parent=base.parent;
    while let Some(id)=parent{
        b.charge(64,c)?;
        let joint=rig.joint(id,false,b,c)?;
        // The entire common parent chain factors out of both weighted
        // surfaces. Each actual local TRS is proved invertible separately.
        if joint.rotation.iter().all(|x|*x==0.){return Err("E_RIG: invalid common diagonal ancestor rotation".into());}
        parent=joint.parent;
    }
    Ok(())
}

fn certify(rig:Rig<'_>,palette:&Palette,b:&mut Budget,c:&AtomicBool)->Result<()>{
    certify_support_law(rig,palette,false,b,c)
}
pub(crate) fn interior_relative_translation_possible(message:&str)->bool{
    relative_can_resolve(message)||rotation_can_resolve(message)||message.starts_with("E_SCOPE: co-driven diagonal joints need the same actual interpolation clock")
}
pub(crate) fn native_interior_relative_translation(asset:&Value,part:&Value,corners:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let palette=native_palette(part,corners,b,c)?;
        certify_support_law(Rig::Native(asset),&palette,true,b,c)
    })
}
pub(crate) fn reopen_interior_relative_translation(asset:&Value,glb:&Value,part:&Value,corners:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,corners,b,c)?;
        certify_support_law(decoded_rig(asset,glb)?,&palette,true,b,c)
    })
}

// Two source joints can use one representative for their linear action but
// retain different translations and positional inverse-bind pivots. A group
// has one exact parent law; distinct groups can have entirely independent
// ancestry, angular channels, controls and scales.
fn same_direction_group(a:&Joint<'_>,z:&Joint<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if a.parent!=z.parent{return Ok(false);}
    let observe=(||->Result<()>{
        common_linear(a,z,b,c)?;
        same_rotation_law(a,z,b,c)?;
        same_stretch_law(a,z,b,c)
    })();
    match observe{
        Ok(())=>Ok(true),
        Err(error) if error.to_string().starts_with("E_UNIDENTIFIED:")=>Ok(false),
        Err(error)=>Err(error),
    }
}
fn certify_interior_grouped(rig:Rig<'_>,palette:&Palette,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let mut support=BTreeSet::new();
    common_interior_partition(palette,b,c)?;
    for row in palette{
        b.reserve(u64::try_from(row.len())?.checked_mul(128).ok_or("E_LIMIT: grouped articulated interior support")?)?;
        support.extend(row.keys().copied());
    }
    let mut representatives:Vec<(usize,Joint<'_>)>=Vec::new();
    let mut groups=BTreeMap::<usize,usize>::new();
    b.reserve(u64::try_from(support.len())?.checked_mul(1024).ok_or("E_LIMIT: actual independent articulated group controls")?)?;
    representatives.try_reserve_exact(support.len())?;
    for id in support{
        let joint=rig.read_joint_policy(id,true,true,true,b,c)?;
        let mut belongs=None;
        for (reference,original) in &representatives{
            b.charge(32,c)?;
            if same_direction_group(original,&joint,b,c)?{belongs=Some(*reference);break;}
        }
        let reference=match belongs{Some(i)=>i,None=>{representatives.push((id,joint));id}};
        groups.insert(id,reference);
    }
    let mut grouped=BTreeMap::<usize,f64>::new();
    for (reference,_) in &representatives{
        let mut fixed=None;
        for row in palette{
            let exact_total=b.with_live_scope(|b|{
                b.reserve(u64::try_from(row.len())?.checked_mul(24).ok_or("E_LIMIT: actual group influence roster")?)?;
                let mut weights=Vec::new();weights.try_reserve_exact(row.len())?;
                for (&id,&weight) in row{
                    b.charge(16,c)?;
                    if groups.get(&id)==Some(reference){weights.push(weight);}
                }
                exact_affine_enclosure(&vec![1.;weights.len()],&weights,0.,b,c)
            })?;
            let [lo,hi]=exact_total;
            if lo!=hi||lo<=0.||fixed.is_some_and(|prior|prior!=lo){
                return Err("E_UNIDENTIFIED: protected interior linear group weight varies over the actual face or is not representable".into());
            }
            fixed=Some(lo);
        }
        b.reserve(96)?;
        grouped.insert(*reference,fixed.ok_or("E_INVARIANT: actual grouped interior weight")?);
    }
    // Each corner and the inserted point see the same convex matrix sum.
    // Certify its rank directly over all committed ancestor controls and
    // unrelated clocks, rather than demanding a single ancestor or axis.
    b.reserve(u64::try_from(grouped.len())?.checked_mul(384).ok_or("E_LIMIT: actual representative rank proof")?)?;
    let rank_palette=std::array::from_fn(|_|grouped.clone());
    uniform::certify(rig,&rank_palette,b,c)
}
pub(crate) fn interior_grouped_possible(message:&str)->bool{
    message.starts_with("E_SCOPE: independently weighted diagonal joints do not travel as siblings")||
        message.starts_with("E_UNIDENTIFIED: sibling effective linear maps differ")||
        message.starts_with("E_UNIDENTIFIED: different supporting ")||
        message.starts_with("E_UNIDENTIFIED: a supporting interior joint does not share the actual ")
}
pub(crate) fn native_interior_grouped(asset:&Value,part:&Value,corners:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=native_palette(part,corners,b,c)?;
        certify_interior_grouped(Rig::Native(asset),&palette,b,c)
    })
}
pub(crate) fn reopen_interior_grouped(asset:&Value,glb:&Value,part:&Value,corners:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,corners,b,c)?;
        certify_interior_grouped(decoded_rig(asset,glb)?,&palette,b,c)
    })
}

#[path="owned_surface_interior_rotational_moments.rs"]mod rotational_moments;
pub(crate) fn interior_axis_moment_possible(message:&str)->bool{
    message.starts_with("E_UNIDENTIFIED: protected interior linear group weight varies over the actual face")
}
pub(crate) fn native_interior_axis_moments(asset:&Value,part:&Value,corners:[usize;4],bary:Vec3,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=native_palette(part,corners,b,c)?;
        rotational_moments::certify(Rig::Native(asset),part,corners,bary,&palette,b,c)
    })
}
pub(crate) fn reopen_interior_axis_moments(asset:&Value,glb:&Value,part:&Value,corners:[usize;4],bary:Vec3,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,corners,b,c)?;
        rotational_moments::certify(decoded_rig(asset,glb)?,part,corners,bary,&palette,b,c)
    })
}

pub(crate) fn interior_independent_axis_moment_possible(message:&str)->bool{
    message.starts_with("E_UNIDENTIFIED: balanced relative rotations have no single exact principal axis")||
        message.starts_with("E_UNIDENTIFIED: a balanced relative rotation leaves the strict positive-cosine cone")
}
pub(crate) fn native_interior_independent_moments(asset:&Value,part:&Value,corners:[usize;4],bary:Vec3,lit:Option<Option<&Track<'_>>>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=native_palette(part,corners,b,c)?;
        rotational_moments::certify_independent_axes(Rig::Native(asset),part,corners,bary,&palette,lit,b,c)
    })
}
pub(crate) fn reopen_interior_independent_moments(asset:&Value,glb:&Value,part:&Value,corners:[usize;4],bary:Vec3,lit:Option<Option<&Track<'_>>>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,corners,b,c)?;
        rotational_moments::certify_independent_axes(decoded_rig(asset,glb)?,part,corners,bary,&palette,lit,b,c)
    })
}

/// Returns true only for the additional independently checked nonuniform law.
pub(crate) fn native(asset:&Value,part:&Value,quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let ids=rows(&part["joint_indices"])?;let weights=rows(&part["weights"])?;
    if ids.is_empty()&&weights.is_empty(){return Ok(false);}
    if quad.iter().any(|&v|ids.get(v).is_none()||weights.get(v).is_none()){
        return Err("E_BINDING: incomplete selected diagonal influence rows".into());
    }
    b.with_live_scope(|b|->Result<bool>{
        let palette=native_palette(part,quad,b,c)?;
        if palette.iter().all(|row|*row==palette[0]){
            uniform::certify(Rig::Native(asset),&palette,b,c)?;
            return Ok(false);
        }
        certify(Rig::Native(asset),&palette,b,c)?;
        Ok(true)
    })
}
fn decoded_rig<'a>(asset:&'a Value,glb:&'a Value)->Result<Rig<'a>>{
    // One authored native timeline exports as one clip; merging channels
    // from two mutually exclusive reopened clips is not a replay of it.
    if !glb["animations"].is_null()&&rows(&glb["animations"])?.len()>1{
        return Err("E_EXPORT: protected diagonal needs a single actual conventional animation clip".into());
    }
    let skins=rows(&glb["skins"])?;
    if skins.len()!=1{return Err("E_EXPORT: actual common-affine diagonal skin ownership".into());}
    let ids=rows(&skins[0]["joints"])?;let inverses=rows(&skins[0]["inverseBindMatrices"])?;
    if ids.len()!=inverses.len()||ids.len()!=rows(&asset["joints"])?.len(){
        return Err("E_EXPORT: complete independently decoded diagonal inverse-bind bank".into());
    }
    Ok(Rig::Decoded{native:asset,glb,ids,inverses})
}
pub(crate) fn reopen(asset:&Value,glb:&Value,part:&Value,quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|->Result<()>{
        let palette=actual_palette(part,quad,b,c)?;
        certify(decoded_rig(asset,glb)?,&palette,b,c)
    })
}
pub(crate) fn native_relative(asset:&Value,part:&Value,quad:[usize;4],morph:Option<&Track<'_>>,authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=native_palette(part,quad,b,c)?;
        relative::certify(Rig::Native(asset),part,quad,&palette,morph,authority,b,c)
    })
}
pub(crate) fn reopen_uniform(asset:&Value,glb:&Value,part:&Value,quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,quad,b,c)?;
        uniform::certify(decoded_rig(asset,glb)?,&palette,b,c)
    })
}
pub(crate) fn reopen_relative(asset:&Value,glb:&Value,part:&Value,quad:[usize;4],morph:Option<&Track<'_>>,authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,quad,b,c)?;
        relative::certify(decoded_rig(asset,glb)?,part,quad,&palette,morph,authority,b,c)
    })
}
#[derive(Clone,Copy,PartialEq,Eq)]
pub(crate) enum RotationWitness{Dominant,PrincipalCone,SharedCone,HingeRails}
impl RotationWitness{
    pub(crate) const fn field(self)->&'static str{
        match self{
            Self::Dominant=>"dominantRelativeRotationSkin",
            Self::PrincipalCone=>"principalAxisRelativeRotationSkin",
            Self::SharedCone=>"sharedQuaternionConeRelativeRotationSkin",
            Self::HingeRails=>"principalAxisHingeRailRotationSkin",
        }
    }
}
pub(crate) fn native_rotating(asset:&Value,part:&Value,quad:[usize;4],morph:Option<&Track<'_>>,authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<(usize,RotationWitness)>{
    b.with_live_scope(|b|{
        let palette=native_palette(part,quad,b,c)?;
        rotating::certify(Rig::Native(asset),part,quad,&palette,morph,authority,b,c)
    })
}
pub(crate) fn reopen_rotating(asset:&Value,glb:&Value,part:&Value,quad:[usize;4],morph:Option<&Track<'_>>,authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<(usize,RotationWitness)>{
    b.with_live_scope(|b|{
        let palette=actual_palette(part,quad,b,c)?;
        rotating::certify(decoded_rig(asset,glb)?,part,quad,&palette,morph,authority,b,c)
    })
}
pub(crate) fn rotation_can_resolve(message:&str)->bool{
    message.starts_with("E_SCOPE: actual diagonal support joints need translation-only motion")||
        message.starts_with("E_SCOPE: exact common-affine support needs identity sibling rotation")
}
pub(crate) fn relative_can_resolve(message:&str)->bool{
    message.starts_with("E_UNIDENTIFIED: sibling rest translations and inverse bind pivots do not cancel")||
        message.starts_with("E_UNIDENTIFIED: actual diagonal translation key changes the common affine map")||
        message.starts_with("E_UNIDENTIFIED: actual diagonal sibling cubic rates differ")||
        message.starts_with("E_SCOPE: missing corresponding actual diagonal sibling track")
}

#[cfg(test)]
mod fixtures{
    use super::*;
    use serde_json::json;
    #[test]
    fn equal_corner_palettes_do_not_hide_singular_blended_articulation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<29);let quad=[0,1,2,3];
        let joint=|name:&str,parent:Value|json!({"id":name,"parent":parent,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let inverse=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let flat=(0..4).flat_map(|j|(0..4).map(move|i|inverse[i][j])).collect::<Vec<_>>();
        let mut asset=json!({"joints":[joint("root",Value::Null),joint("arm",json!(0)),joint("tip",json!(1))],
            "inverse_bind_matrices":[inverse,inverse,inverse],
            "timeline":{"channels":[
                {"target":{"kind":"joint","id":"tip"},"path":"rotation","times":[0.,2.],
                    "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]},
                {"target":{"kind":"joint","id":"arm"},"path":"scale","times":[0.,1.],
                    "interpolation":"LINEAR","samples":[[1.,1.,1.],[1.125,1.,1.]]}]}});
        let mut part=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "joint_indices":vec![[1,2];4],"weights":vec![[0.875,0.125];4],
            "jointSets":{"0":vec![[1,2,0,0];4]},"weightSets":{"0":vec![[0.875,0.125,0.,0.];4]}});
        let node=|index:usize,name:&str,children:Value|json!({"index":index,"name":name,
            "children":children,"translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let mut glb=json!({"nodes":[node(0,"root",json!([1])),node(1,"arm",json!([2])),node(2,"tip",json!([]))],
            "document":{"nodes":[{},{},{}]},"skins":[{"joints":[0,1,2],"inverseBindMatrices":[flat.clone(),flat.clone(),flat]}],
            "animations":[{"channels":[
                {"target":{"node":2,"path":"rotation"},"times":[0.,2.],"sampleWidth":4,
                    "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]},
                {"target":{"node":1,"path":"scale"},"times":[0.,1.],"sampleWidth":3,
                    "interpolation":"LINEAR","samples":[[1.,1.,1.],[1.125,1.,1.]]}]}]});
        // Distinct ancestors and separate clocks retain the same affine
        // spatial field at each corner. They need no sibling-only shortcut.
        assert!(!native(&asset,&part,quad,&mut b,&c).unwrap());
        assert!(reopen_uniform(&asset,&glb,&part,quad,&mut b,&c).unwrap()>1);
        part["weights"]=json!(vec![[0.5,0.5];4]);
        part["weightSets"]["0"]=json!(vec![[0.5,0.5,0.,0.];4]);
        assert!(native(&asset,&part,quad,&mut b,&c).is_err());
        assert!(reopen_uniform(&asset,&glb,&part,quad,&mut b,&c).is_err());
        part["weights"]=json!(vec![[0.875,0.125];4]);
        part["weightSets"]["0"]=json!(vec![[0.875,0.125,0.,0.];4]);
        glb["animations"][0]["channels"][1]["samples"][1][0]=json!(1.25);
        assert!(reopen_uniform(&asset,&glb,&part,quad,&mut b,&c).is_err());
        asset["timeline"]["channels"][1]["samples"][1][0]=json!(0.);
        assert!(native(&asset,&part,quad,&mut b,&c).is_err());
    }
    #[test]
    fn exact_common_interior_normalization_uses_equal_raw_sums_not_rounded_unity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=f64::from(0.1f32);
        let z=f64::from(0.9f32);
        assert_ne!(a+z,1.);
        let first=BTreeMap::from([(1usize,a),(2,z)]);
        let second=BTreeMap::from([(1usize,z),(2,a)]);
        let third=BTreeMap::from([(0usize,a),(2,z)]);
        let mut palette=[first.clone(),second,third,first];
        assert!(common_interior_partition(&palette,&mut b,&c).is_ok());
        palette[3].insert(1,f64::from(f32::from_bits(0.1f32.to_bits()+1)));
        assert!(common_interior_partition(&palette,&mut b,&c).is_err());
    }

    #[test]
    fn protected_joint_checks_do_not_certify_an_invertible_but_substituted_static_rig(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut asset=json!({"joints":[{"id":"root","parent":null,"translation":[0.1,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]}],
            "inverse_bind_matrices":[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]]});
        let mut glb=json!({"nodes":[{"index":0,"name":"root","children":[],"translation":[f64::from(0.1f32),0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]}],"document":{"nodes":[{}]},
            "skins":[{"joints":[0],"inverseBindMatrices":[[1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.]]}]});
        assert!(decoded_rig(&asset,&glb).unwrap().joint(0,true,&mut b,&c).is_ok());
        glb["nodes"][0]["translation"][0]=json!(0.125);
        assert!(decoded_rig(&asset,&glb).unwrap().joint(0,true,&mut b,&c).is_err());
        asset["joints"][0]["translation"][0]=json!(0.125);
        glb["skins"][0]["inverseBindMatrices"][0][12]=json!(0.5);
        assert!(decoded_rig(&asset,&glb).unwrap().joint(0,true,&mut b,&c).is_err());
    }

    #[test]
    fn protected_uniform_palette_readback_accepts_exact_wire_roundoff_but_not_substituted_weights(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);let quad=[0,1,2,3];
        let joint=|name:&str|json!({"id":name,"parent":null,"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let i=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let flat=(0..4).flat_map(|j|(0..4).map(move|k|i[k][j])).collect::<Vec<_>>();
        let scene=json!({"joints":[joint("a"),joint("z")],"inverse_bind_matrices":[i,i]});
        let native=[0.1,0.9];let actual=native.map(|v|f64::from(v as f32));
        assert_ne!(actual[0]+actual[1],1.);
        let original=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "joint_indices":vec![[0,1];4],"weights":vec![native;4]});
        let mut decoded=json!({"vertices":original["vertices"],"jointSets":{"0":vec![[0,1,0,0];4]},
            "weightSets":{"0":vec![[actual[0],actual[1],0.,0.];4]}});
        let node=|index:usize,id:&str|json!({"index":index,"name":id,"children":[],"translation":[0.,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let glb=json!({"nodes":[node(0,"a"),node(1,"z")],"document":{"nodes":[{},{}]},
            "skins":[{"joints":[0,1],"inverseBindMatrices":[flat.clone(),flat]}]});
        let cap=b.live_bytes;
        bind_wire_palette(&original,&decoded,quad,&mut b,&c).unwrap();
        assert_eq!(b.live_bytes,cap);
        assert!(reopen_uniform(&scene,&glb,&decoded,quad,&mut b,&c).is_ok());
        let next=f32::from_bits((native[0] as f32).to_bits()+1);
        for n in 0..4{decoded["weightSets"]["0"][n][0]=json!(f64::from(next));}
        assert!(reopen_uniform(&scene,&glb,&decoded,quad,&mut b,&c).is_ok());
        assert!(bind_wire_palette(&original,&decoded,quad,&mut b,&c).is_err());
        for n in 0..4{decoded["weightSets"]["0"][n][0]=json!(0.01);}
        assert!(reopen_uniform(&scene,&glb,&decoded,quad,&mut b,&c).is_err());
    }

    #[test]
    fn actual_blended_siblings_keep_one_moving_affine_map_across_distinct_bind_pivots(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);let quad=[0,1,2,3];
        let joint=|id:&str,parent:Value,x:f64|json!({"id":id,"parent":parent,"translation":[x,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let inverse=|x:f64| [[1.,0.,0.,x],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let node=|idx:usize,id:&str,x:f64,children:Value|json!({"name":id,"index":idx,"children":children,
            "translation":[x,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let flat=|matrix:Matrix|(0..4).flat_map(|j|(0..4).map(move|i|matrix[i][j])).collect::<Vec<_>>();
        let rate=[0.25,0.,0.];let zero=[0.;3];
        let authored=|id:&str,x:f64|json!({"target":{"kind":"joint","id":id},"path":"translation","interpolation":"CUBICSPLINE",
            "samples":[[zero,[x,0.,0.],rate],[rate,[x+1.,0.,0.],zero]]});
        let decoded=|id:usize,x:f64|json!({"target":{"node":id,"path":"translation"},"times":[0.,1.],"sampleWidth":3,
            "interpolation":"CUBICSPLINE","samples":[zero,[x,0.,0.],rate,rate,[x+1.,0.,0.],zero]});
        let mut asset=json!({"joints":[joint("root",Value::Null,0.),joint("a",json!(0),1.),joint("z",json!(0),2.)],
            "inverse_bind_matrices":[inverse(0.),inverse(-1.),inverse(-2.)],
            "timeline":{"times":[0.,1.],"channels":[authored("a",1.),authored("z",2.)]}});
        let mut part=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "joint_indices":[[1],[2],[1,2],[1,2]],"weights":[[1.],[1.],[0.25,0.75],[0.75,0.25]],
            "jointSets":{"0":[[1,0,0,0],[2,0,0,0],[1,2,0,0],[1,2,0,0]]},
            "weightSets":{"0":[[1.,0.,0.,0.],[1.,0.,0.,0.],[0.25,0.75,0.,0.],[0.75,0.25,0.,0.]]}});
        assert!(native(&asset,&part,quad,&mut b,&c).unwrap());
        let mut glb=json!({"nodes":[{"index":0,"mesh":0,"children":[]},node(1,"root",0.,json!([2,3])),
            node(2,"a",1.,json!([])),node(3,"z",2.,json!([]))],"document":{"nodes":[{},{},{},{}]},
            "skins":[{"joints":[1,2,3],"inverseBindMatrices":[flat(inverse(0.)),flat(inverse(-1.)),flat(inverse(-2.))]}],
            "animations":[{"channels":[decoded(2,1.),decoded(3,2.)]}]});
        reopen(&asset,&glb,&part,quad,&mut b,&c).unwrap();

        // The conventional accessor bank can be present without sharing
        // the intended effective transform.
        glb["skins"][0]["inverseBindMatrices"][2][12]=json!(-1.75);
        assert!(reopen(&asset,&glb,&part,quad,&mut b,&c).is_err());
        glb["skins"][0]["inverseBindMatrices"][2][12]=json!(-2.);
        glb["animations"][0]["channels"][1]["samples"][2][0]=json!(0.5);
        assert!(reopen(&asset,&glb,&part,quad,&mut b,&c).is_err());
        glb["animations"][0]["channels"][1]["samples"][2][0]=json!(0.25);
        part["weightSets"]["0"][3][1]=json!(0.125);
        assert!(reopen(&asset,&glb,&part,quad,&mut b,&c).is_err());
        part["weightSets"]["0"][3][1]=json!(0.25);
        glb["nodes"][1]["children"]=json!([2]);
        assert!(reopen(&asset,&glb,&part,quad,&mut b,&c).is_err());
        glb["nodes"][1]["children"]=json!([2,3]);

        // Both independently weighted siblings inherit this actual rotating,
        // asynchronously scaling root. These tracks factor out of the
        // diagonal rather than becoming false mismatched sibling controls.
        asset["timeline"]["channels"].as_array_mut().unwrap().extend([
            json!({"target":{"kind":"joint","id":"root"},"path":"rotation","times":[0.,2.],
                "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]}),
            json!({"target":{"kind":"joint","id":"root"},"path":"scale","times":[0.,2.],
                "interpolation":"CUBICSPLINE","samples":[[[0.,0.,0.],[1.,1.,1.],[0.25,0.,0.]],
                    [[-0.25,0.,0.],[1.,1.,1.],[0.,0.,0.]]]})]);
        glb["animations"][0]["channels"].as_array_mut().unwrap().extend([
            json!({"target":{"node":1,"path":"rotation"},"times":[0.,2.],"sampleWidth":4,
                "interpolation":"LINEAR","samples":[[0.,0.,0.,1.],[0.,0.,1.,0.]]}),
            json!({"target":{"node":1,"path":"scale"},"times":[0.,2.],"sampleWidth":3,
                "interpolation":"CUBICSPLINE","samples":[[0.,0.,0.],[1.,1.,1.],[0.25,0.,0.],
                    [-0.25,0.,0.],[1.,1.,1.],[0.,0.,0.]]})]);
        assert!(native(&asset,&part,quad,&mut b,&c).unwrap());
        reopen(&asset,&glb,&part,quad,&mut b,&c).unwrap();
        let mut bad_native=asset.clone();let mut bad_glb=glb.clone();
        bad_native["timeline"]["channels"][3]["samples"][0][2][0]=json!(-2.);
        bad_native["timeline"]["channels"][3]["samples"][1][0][0]=json!(2.);
        bad_glb["animations"][0]["channels"][3]["samples"][2][0]=json!(-2.);
        bad_glb["animations"][0]["channels"][3]["samples"][3][0]=json!(2.);
        assert!(native(&bad_native,&part,quad,&mut b,&c).is_err());
        assert!(reopen(&bad_native,&bad_glb,&part,quad,&mut b,&c).is_err());
        bad_native=asset.clone();bad_glb=glb.clone();
        bad_native["timeline"]["channels"][2]["interpolation"]=json!("CUBICSPLINE");
        bad_native["timeline"]["channels"][2]["samples"]=json!([[[0.,0.,0.,0.],[0.,0.,0.,1.],[0.,0.,0.,-2.]],
            [[0.,0.,0.,2.],[0.,0.,0.,1.],[0.,0.,0.,0.]]]);
        bad_glb["animations"][0]["channels"][2]["interpolation"]=json!("CUBICSPLINE");
        bad_glb["animations"][0]["channels"][2]["samples"]=json!([[0.,0.,0.,0.],[0.,0.,0.,1.],[0.,0.,0.,-2.],
            [0.,0.,0.,2.],[0.,0.,0.,1.],[0.,0.,0.,0.]]);
        assert!(native(&bad_native,&part,quad,&mut b,&c).is_err());
        assert!(reopen(&bad_native,&bad_glb,&part,quad,&mut b,&c).is_err());


        asset["timeline"]["channels"][1]["samples"][0][2][0]=json!(0.5);
        assert!(native(&asset,&part,quad,&mut b,&c).is_err());
        asset["timeline"]["channels"][1]["samples"][0][2][0]=json!(0.25);
        asset["joints"][0]["scale"][1]=json!(0.);
        assert!(native(&asset,&part,quad,&mut b,&c).is_err());
    }
}

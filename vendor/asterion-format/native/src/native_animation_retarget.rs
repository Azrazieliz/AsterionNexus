//! Exact owner-supplied authored 3D motion mapped onto a different editable
//! rig. This is native structural transfer, not a learned identity or an
//! inferred physical capture. Only unambiguous source/target correspondences
//! and observable rest-frame axes can transfer a channel.
use super::*;
use crate::{owned_spatial_rotation as rotation,owned_spatial_translation as travel};

pub(super) const SCHEMA:&str="asterion.e04-authored-structural-retarget/1";
type Basis=[Vec3;3]; // proper orthonormal columns in a given local frame
const AXIS_EPS:f64=32.*f32::EPSILON as f64;

fn unit(v:Vec3)->Option<Vec3>{let n=norm(v);(n.is_finite()&&n>0.).then(||scale(v,1./n))}
fn vector(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|r|(0..3).map(|i|m[r][i]*p[i]).sum())}
fn basis(primary:Vec3,secondary:Vec3)->Option<Basis>{
    let x=unit(primary)?;let s=unit(secondary)?;let z=cross(x,s);
    // A direction alone cannot establish twist. Only a genuinely distinct
    // observed second direction, above source float precision, defines it.
    if norm(z)<=AXIS_EPS{return None;}
    let z=unit(z)?;Some([x,unit(cross(z,x))?,z])
}
fn reexpress(from:Basis,to:Basis,v:Vec3)->Vec3{
    (0..3).fold(ZERO,|sum,i|add(sum,scale(to[i],dot(from[i],v))))
}
#[derive(Clone,Copy)]enum Axes{Full(Basis,Basis),Axial(Vec3,Vec3),Same,UniformOnly}
impl Axes{
    fn vector(self,v:Vec3)->Option<Vec3>{
        match self{
            Self::Full(a,z)=>Some(reexpress(a,z,v)),Self::Same=>Some(v),Self::UniformOnly=>None,
            Self::Axial(a,z)=>{let projection=dot(a,v);let residual=norm(sub(v,scale(a,projection)));
                (residual<=AXIS_EPS*norm(v)).then(||scale(z,projection))}
        }
    }
    fn quaternion(self,q:Quat)->Option<Quat>{
        let v=self.vector([q[0],q[1],q[2]])?;
        qnormalize([v[0],v[1],v[2],q[3]]).ok()
    }
    /// Relative local stretch is a second-rank tensor, not a vector. A
    /// target GLB scale channel may encode it only if its off-diagonal
    /// terms are below original accessor precision. No silent shear or
    /// change of rest bind transform.
    fn stretch(self,ratio:Vec3)->Option<Vec3>{
        if ratio.iter().any(|v|!v.is_finite()||*v<=0.){return None;}
        let magnitude=ratio.iter().copied().fold(0.,f64::max);let tolerance=AXIS_EPS*magnitude;
        let uniform=ratio.iter().all(|v|(*v-ratio[0]).abs()<=tolerance);
        if matches!(self,Self::Same){return Some(ratio);}
        if uniform{return Some([ratio.iter().sum::<f64>()/3.;3]);}
        let mut m=[[0.;3];3];
        match self{
            Self::Full(a,z)=>{
                let columns:[Vec3;3]=std::array::from_fn(|i|{let e=std::array::from_fn(|j|if i==j{1.}else{0.});reexpress(a,z,e)});
                for r in 0..3{for c in 0..3{m[r][c]=(0..3).map(|k|columns[k][r]*ratio[k]*columns[k][c]).sum();}}
            },
            Self::Axial(a,z)=>{
                let along=(0..3).map(|i|a[i]*a[i]*ratio[i]).sum::<f64>();
                let transverse=(ratio.iter().sum::<f64>()-along)*0.5;
                // Unknown twist cannot resolve independent transverse
                // stretches. The source field itself must be invariant
                // to that unobserved rotation around the measured axis.
                for r in 0..3{for c in 0..3{
                    let predicted=(if r==c{transverse}else{0.})+(along-transverse)*a[r]*a[c];
                    let actual=if r==c{ratio[r]}else{0.};
                    if (predicted-actual).abs()>tolerance{return None;}
                    m[r][c]=(if r==c{transverse}else{0.})+(along-transverse)*z[r]*z[c];
                }}
            },
            Self::UniformOnly|Self::Same=>return None,
        }
        if (0..3).any(|r|(0..3).any(|c|r!=c&&m[r][c].abs()>tolerance)){return None;}
        let result=std::array::from_fn(|i|m[i][i]);
        result.iter().all(|v|v.is_finite()&&*v>0.).then_some(result)
    }
    fn label(self)->&'static str{match self{Self::Full(..)=>"observed-rest-frame",Self::Axial(..)=>"observed-axis-only",Self::Same=>"exact-same-source-rest",Self::UniformOnly=>"orientation-invariant-uniform-stretch"}}
}
/// Slots are already ancestors-first in the exact active GLB scene. Shape is
/// the unordered subtree signature, not a glTF ordinal or English bone name.
#[derive(Clone)]struct Topology{
    parents:Vec<Option<usize>>,children:Vec<Vec<usize>>,roots:Vec<usize>,end:Vec<usize>,shape:Vec<String>,names:Vec<Option<String>>,points:Vec<Vec3>,
}
impl Topology{
    fn build(rig:&Rig,doc:&gltf::Document,b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        let n=rig.joints.len();b.reserve((n as u64).checked_mul(384).ok_or("E_LIMIT: actual retarget topology")?)?;
        let mut children=vec![Vec::<usize>::new();n];let mut roots=Vec::new();
        for(i,parent)in rig.joint_parents.iter().enumerate(){b.charge(32,c)?;
            if let Some(p)=parent{if *p>=i{return Err("E_TOPOLOGY: actual joint order".into());}children[*p].push(i);}else{roots.push(i);}
        }
        let mut end=(1..=n).collect::<Vec<_>>();let mut shape=vec![String::new();n];
        for i in (0..n).rev(){
            b.charge((children[i].len()as u64).checked_mul(96).and_then(|v|v.checked_add(96)).ok_or("E_LIMIT: actual subtree signature")?,c)?;
            let mut signatures=children[i].iter().map(|&j|{end[i]=end[i].max(end[j]);shape[j].as_str()}).collect::<Vec<_>>();
            signatures.sort_unstable();
            let mut hash=Sha256::new();hash.update((signatures.len()as u64).to_le_bytes());for x in signatures{hash.update(x.as_bytes());}
            shape[i]=format!("{:x}",hash.finalize());
        }
        let names=rig.joints.iter().map(|&i|doc.nodes().nth(i).and_then(|n|n.name().map(str::to_owned))
            .filter(|s|!s.trim().is_empty())).collect();
        let points=rig.joints.iter().map(|&i|origin(rig.rest[i])).collect();
        Ok(Self{parents:rig.joint_parents.clone(),children,roots,end,shape,names,points})
    }
    fn ancestor(&self,a:usize,z:usize)->bool{a!=z&&a<=z&&z<self.end[a]}
    fn siblings(&self,parent:Option<usize>)->&[usize]{parent.map_or(self.roots.as_slice(),|p|self.children[p].as_slice())}
    fn distances(&self,from:usize)->Vec<usize>{
        // Tree path distance over real rig edges; root-disconnected anchors
        // sort last. No artificial link is synthesized between subjects.
        let mut result=vec![usize::MAX;self.parents.len()];result[from]=0;
        let mut pending=vec![from];while let Some(v)=pending.pop(){let n=result[v]+1;
            for k in self.parents[v].into_iter().chain(self.children[v].iter().copied()){
                if result[k]==usize::MAX{result[k]=n;pending.push(k);}
            }
        }result
    }
}
#[derive(Clone)]struct Correspondence{slots:BTreeMap<usize,usize>,evidence:BTreeMap<usize,&'static str>}
fn compatible(a:&Topology,z:&Topology,p:(usize,usize),q:(usize,usize))->bool{
    a.ancestor(p.0,q.0)==z.ancestor(p.1,q.1)&&a.ancestor(q.0,p.0)==z.ancestor(q.1,p.1)
}
fn add_pair(mapping:&mut Correspondence,a:&Topology,z:&Topology,source:usize,target:usize,why:&'static str,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
    if mapping.slots.contains_key(&source)||mapping.slots.values().any(|&v|v==target){return Ok(false);}
    for (&s,&t) in &mapping.slots{b.charge(12,c)?;if !compatible(a,z,(source,target),(s,t)){return Ok(false);}}
    mapping.slots.insert(source,target);mapping.evidence.insert(source,why);Ok(true)
}
fn unique_names(t:&Topology)->BTreeMap<String,usize>{
    let mut groups=BTreeMap::<String,Vec<usize>>::new();
    for(i,name)in t.names.iter().enumerate(){if let Some(name)=name{groups.entry(name.clone()).or_default().push(i);}}
    groups.into_iter().filter_map(|(name,v)|(v.len()==1).then(||(name,v[0]))).collect()
}
/// Derive a pair of aligned world bases from already-established, real
/// corresponding rest points. Used only to disambiguate equal-topology
/// siblings; without two independent directions they remain ambiguous.
fn alignment(a:&Topology,z:&Topology,origin:(Vec3,Vec3),map:&Correspondence,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Basis,Basis)>>{
    let vectors=map.slots.iter().filter_map(|(&s,&t)|{
        let x=unit(sub(a.points[s],origin.0))?;let y=unit(sub(z.points[t],origin.1))?;Some((x,y))
    }).collect::<Vec<_>>();
    let mut best=None;let mut leverage=0.;
    for(i,&(x,y))in vectors.iter().enumerate(){for &(u,v)in &vectors[i+1..]{
        b.charge(64,c)?;let measure=norm(cross(x,u)).min(norm(cross(y,v)));
        if measure>leverage{if let(Some(s),Some(t))=(basis(x,u),basis(y,v)){best=Some((s,t));leverage=measure;}}
    }}Ok(best)
}
fn correspondence(a:&Topology,z:&Topology,same:bool,b:&mut Numeric,c:&AtomicBool)->Result<Correspondence>{
    let mut map=Correspondence{slots:BTreeMap::new(),evidence:BTreeMap::new()};
    if same {
        if a.parents!=z.parents||a.points!=z.points{return Err("E_INTEGRITY: same original retarget topology changed".into());}
        for i in 0..a.parents.len(){map.slots.insert(i,i);map.evidence.insert(i,"same-original-joint");}
        return Ok(map);
    }
    let sn=unique_names(a);let tn=unique_names(z);
    let candidates=sn.iter().filter_map(|(name,&s)|tn.get(name).map(|&t|(s,t))).collect::<Vec<_>>();
    // Reject conflicting name anchors symmetrically, not by traversal order.
    for &p in &candidates{
        let mut conflict=false;
        for &q in &candidates{b.charge(16,c)?;if p!=q&&!compatible(a,z,p,q){conflict=true;break;}}
        if !conflict{add_pair(&mut map,a,z,p.0,p.1,"unique-authored-name-and-ancestry",b,c)?;}
    }
    loop{
        let mut changed=false;
        let parents=std::iter::once((None,None)).chain(map.slots.iter().map(|(&s,&t)|(Some(s),Some(t)))).collect::<Vec<_>>();
        for(parent_s,parent_t)in parents{
            let target_used=map.slots.values().copied().collect::<BTreeSet<_>>();
            let source=a.siblings(parent_s).iter().copied().filter(|v|!map.slots.contains_key(v)).collect::<Vec<_>>();
            let target=z.siblings(parent_t).iter().copied().filter(|v|!target_used.contains(v)).collect::<Vec<_>>();
            let mut unresolved=Vec::new();
            for &s in &source{
                b.charge((source.len()+target.len())as u64*16,c)?;
                let matches=target.iter().copied().filter(|&t|a.shape[s]==z.shape[t]).collect::<Vec<_>>();
                let unique=source.iter().filter(|&&i|a.shape[i]==a.shape[s]).count()==1&&matches.len()==1;
                if unique{changed|=add_pair(&mut map,a,z,s,matches[0],"unique-observed-subtree",b,c)?;}
                else if !matches.is_empty(){unresolved.push((s,matches));}
            }
            let anchor=match(parent_s,parent_t){(Some(s),Some(t))=>Some((a.points[s],z.points[t])),
                _=>map.slots.iter().next().map(|(&s,&t)|(a.points[s],z.points[t]))};
            let Some(anchor)=anchor else{continue};
            let Some((from,to))=alignment(a,z,anchor,&map,b,c)? else{continue};
            let used=map.slots.values().copied().collect::<BTreeSet<_>>();
            let mut pairs=Vec::<(usize,usize,f64)>::new();
            for(s,matches)in unresolved{
                if map.slots.contains_key(&s){continue;}let Some(direction)=unit(sub(a.points[s],anchor.0))else{continue};
                let transferred=reexpress(from,to,direction);
                for t in matches.into_iter().filter(|t|!used.contains(t)){
                    b.charge(48,c)?;let Some(other)=unit(sub(z.points[t],anchor.1))else{continue};
                    let score=dot(transferred,other);pairs.push((s,t,score));
                }
            }
            // Real directional evidence must be unique in both directions
            // and in the same hemisphere; equal/symmetric alternatives are
            // left unresolved instead of selecting by an ordinal.
            for &(s,t,score)in &pairs{
                if score<=0.{continue;}let mut unique=true;
                for &(x,y,other)in &pairs{b.charge(8,c)?;
                    if (x==s||y==t)&&(x!=s||y!=t)&&score-other<=AXIS_EPS{unique=false;break;}}
                if unique{changed|=add_pair(&mut map,a,z,s,t,"matched-rest-directions-and-subtree",b,c)?;}
            }
        }
        if !changed{break;}
    }
    Ok(map)
}
/// Joint-local (rotation) or immediate-parent-local (travel) frames from
/// the same actual mapped points in both rest geometries. Nearest joint
/// paths are preferred; unrelated skeletons cannot act as an orientation
/// reference. The second axis may come from an adjacent mapped branch.
fn channel_axes(a:&Rig,z:&Rig,source:&Topology,target:&Topology,map:&Correspondence,s:usize,t:usize,
    parent_space:bool,same:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<Axes>>{
    if same{return Ok(Some(Axes::Same));}
    let sn=a.joints[s];let tn=z.joints[t];
    let aw=if parent_space{a.parents[sn].map_or(identity(),|p|a.rest[p])}else{a.rest[sn]};
    let zw=if parent_space{z.parents[tn].map_or(identity(),|p|z.rest[p])}else{z.rest[tn]};
    let ai=inverse(aw)?;let zi=inverse(zw)?;
    let sd=source.distances(s);let td=target.distances(t);
    b.charge((sd.len()+td.len())as u64*16,c)?;
    let mut vectors=Vec::new();
    for (&x,&y)in &map.slots{
        b.charge(96,c)?;
        if x==s||sd[x]==usize::MAX||td[y]==usize::MAX{continue;}
        let Some(v)=unit(vector(ai,sub(source.points[x],source.points[s])))else{continue};
        let Some(w)=unit(vector(zi,sub(target.points[y],target.points[t])))else{continue};
        vectors.push((sd[x].saturating_add(td[y]),x,y,v,w));
    }
    vectors.sort_by_key(|v|(v.0,v.1,v.2));
    let Some(&(_,_,_,first,second))=vectors.first()else{return Ok(None)};
    // Use the nearest independently observed second direction. If none
    // exists only axial components can be transferred without ambiguity.
    for &(_,_,_,v,w)in vectors.iter().skip(1){
        b.charge(64,c)?;
        if let(Some(a),Some(z))=(basis(first,v),basis(second,w)){return Ok(Some(Axes::Full(a,z)));}
    }
    Ok(Some(Axes::Axial(first,second)))
}
enum Samples{Rotation(Vec<[f32;4]>),Translation(Vec<[f32;3]>),Scale(Vec<[f32;3]>)}
struct Channel{
    source:usize,target:usize,axes:Axes,times:Vec<f32>,scheme:&'static str,samples:Samples,metric:Option<(f64,f64)>,track:Track,
}
impl Channel{
    fn stretch_supported_from_original_keys(&self,from:Local,to:Local,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        let Samples::Scale(keys)=&self.samples else{return Ok(true)};
        // A LINEAR stretch stays in the convex diagonal, positive tensor
        // cone when its actual two endpoints do. For cubic glTF Hermite
        // interpolation, verify the equivalent four Bezier controls of
        // each interval. Positivity/representability of all controls is a
        // sufficient whole-interval witness, not a claim about a sampled
        // subset of a potentially singular stretch.
        let check=|v:Vec3|->bool{
            let ratio=std::array::from_fn(|i|v[i]/from.scale[i]);
            self.axes.stretch(ratio).is_some_and(|s|(0..3).all(|i|{
                let v=(s[i]*to.scale[i])as f32;v.is_finite()&&v!=0.
            }))
        };
        let factor=if self.scheme=="CUBICSPLINE"{3}else{1};
        for i in 0..self.times.len(){
            b.charge(96,c)?;let v=keys[i*factor+usize::from(factor==3)].map(f64::from);
            if !check(v){return Ok(false);}
            if factor==3&&i+1<self.times.len(){
                let dt=(f64::from(self.times[i+1])-f64::from(self.times[i]))/3.;
                let first=add(v,scale(keys[i*3+2].map(f64::from),dt));
                let next=keys[(i+1)*3+1].map(f64::from);
                let last=sub(next,scale(keys[(i+1)*3].map(f64::from),dt));
                if !check(first)||!check(last){return Ok(false);}
            }
        }Ok(true)
    }
    fn value(&self,from:Local,to:Local,time:f64)->Result<Option<Vec<f32>>>{
        match &self.samples{
            Samples::Rotation(keys)=>{
                let q=rotation::relative(from.rotation,rotation::sample_checked(&self.times,keys,self.scheme,time,if self.scheme=="CUBICSPLINE"{3}else{1})?)?;
                let Some(q)=self.axes.quaternion(q)else{return Ok(None)};
                let actual=rotation::compose(to.rotation,q)?;
                Ok(Some(actual.map(|v|v as f32).to_vec()))
            },
            Samples::Translation(keys)=>{
                let (sm,tm)=self.metric.ok_or("E_EVIDENCE: original retarget translation metric")?;
                let source=travel::sample_checked(&self.times,keys,self.scheme,time,if self.scheme=="CUBICSPLINE"{3}else{1})?;
                let Some(v)=self.axes.vector(scale(sub(source,from.translation),1./sm))else{return Ok(None)};
                Ok(Some(travel::compose(to.translation,tm,v)?.map(|v|v as f32).to_vec()))
            },
            Samples::Scale(keys)=>{
                let source=travel::sample_checked(&self.times,keys,self.scheme,time,if self.scheme=="CUBICSPLINE"{3}else{1})?;
                let ratio=std::array::from_fn(|k|source[k]/from.scale[k]);
                let Some(stretch)=self.axes.stretch(ratio)else{return Ok(None)};
                let actual=std::array::from_fn::<_,3,_>(|i|(to.scale[i]*stretch[i])as f32);
                if actual.iter().any(|v|!v.is_finite()||*v==0.){return Ok(None);}
                Ok(Some(actual.to_vec()))
            }
        }
    }
}

struct PortableTrack{track:Track,scheme:&'static str,qualified:bool}
pub(super) fn portable_sample(t:&Track,scheme:&str,time:f64)->Result<Vec<f32>>{
    if scheme=="CUBICSPLINE"{
        return crate::scene_asset::sample_portable_cubic_pose(&t.times,&t.values,t.width,t.path=="rotation",time)
    }
    crate::scene_asset::sample_portable_pose(&t.times,&t.values,t.width,t.path=="rotation",scheme=="LINEAR",time)
}
fn qualified_track_moves(v:&PortableTrack,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
    if !v.qualified{return Ok(false)}
    let t=&v.track;let factor=if v.scheme=="CUBICSPLINE"{3}else{1};let offset=usize::from(factor==3);
    let first=&t.values[offset*t.width..(offset+1)*t.width];let rows=t.values.len()/t.width;
    if factor==3&&t.path=="rotation"{
        // A radial quaternion tangent changes normalization, not pose. The
        // actual normalized output, not raw tangent energy, establishes motion.
        let origin=portable_sample(t,v.scheme,f64::from(t.times[0]))?;
        let q=qnormalize(origin.iter().map(|&x|f64::from(x)).collect::<Vec<_>>().try_into().map_err(|_|"E_SHAPE: actual cubic quaternion origin")?)?;
        for pair in t.times.windows(2){for u in [0.,0.2,0.5,0.8,1.]{b.charge(128,c)?;let time=f64::from(pair[0])+(f64::from(pair[1])-f64::from(pair[0]))*u;
            let p=portable_sample(t,v.scheme,time)?;let p=qnormalize(p.iter().map(|&x|f64::from(x)).collect::<Vec<_>>().try_into().map_err(|_|"E_SHAPE: actual cubic quaternion sample")?)?;
            let same=(0..4).all(|k|(p[k]-q[k]).abs()<=AXIS_EPS)||(0..4).all(|k|(p[k]+q[k]).abs()<=AXIS_EPS);if !same{return Ok(true)}
        }}return Ok(false);
    }
    for (i,row)in t.values.chunks_exact(t.width).enumerate(){b.charge(t.width as u64*8,c)?;
        if factor==3&&i%3!=1{
            // First incoming and final outgoing tangents are unused by glTF.
            if i!=0&&i+1!=rows&&row.iter().any(|x|*x!=0.){return Ok(true)}
        }else if row!=first&&!(t.path=="rotation"&&row.iter().zip(first).all(|(&x,&y)|x==-y)){return Ok(true)}
    }Ok(false)
}
fn same_values(ch:&Channel,a:&[f32],z:&[f32])->bool{
    if a.len()!=z.len()||a.iter().chain(z).any(|v|!v.is_finite()){return false;}
    if ch.track.path=="rotation"{
        let sign=if a.iter().zip(z).map(|(&x,&y)|f64::from(x)*f64::from(y)).sum::<f64>()<0.{-1.}else{1.};
        a.iter().zip(z).all(|(&x,&y)|(f64::from(x)-sign*f64::from(y)).abs()<=AXIS_EPS)
    }else{
        let extent=a.iter().chain(z).map(|v|f64::from(v.abs())).fold(ch.metric.map_or(0.,|m|m.1),f64::max);
        a.iter().zip(z).all(|(&x,&y)|(f64::from(x)-f64::from(y)).abs()<=AXIS_EPS*extent.max(f64::MIN_POSITIVE))
    }
}
fn source_at(ch:&Channel,a:&Rig,z:&Rig,lo:f64,hi:f64,duration:f64,time:f64)->Result<Option<Vec<f32>>>{
    ch.value(a.animated[a.joints[ch.source]].unwrap(),z.animated[z.joints[ch.target]].unwrap(),
        lo+(hi-lo)*(time/duration).clamp(0.,1.))
}
pub(super) fn clock_portable(exact:f64,ceil:bool)->f32{
    let mut t=exact as f32;
    if ceil&&f64::from(t)<exact{t=f32::from_bits(t.to_bits()+1);}
    if !ceil&&f64::from(t)>exact{t=f32::from_bits(t.to_bits()-1);}
    t
}
/// The actual authored cubic Hermite values describe affine/linear physical
/// fields before materialization. Transfer the Bezier control points through
/// the same rest chart before scaling tangents to the *actual* portable clock.
/// Do not apply a position offset to a derivative or normalize control
/// quaternions individually (either would change the authored motion law).
fn cubic_key(ch:&Channel,i:usize,slot:usize)->[f64;4]{match &ch.samples{
    Samples::Rotation(v)=>v[3*i+slot].map(f64::from),
    Samples::Translation(v)|Samples::Scale(v)=>{let v=v[3*i+slot];[f64::from(v[0]),f64::from(v[1]),f64::from(v[2]),0.]}
}}
fn cubic_control(ch:&Channel,from:Local,to:Local,raw:[f64;4])->Result<Option<[f64;4]>>{
    let v=[raw[0],raw[1],raw[2]];
    let out=match ch.track.path{
        "rotation"=>{
            let rest=qnormalize(from.rotation)?;let relative=rotation::mul([-rest[0],-rest[1],-rest[2],rest[3]],raw);
            let Some(axis)=ch.axes.vector([relative[0],relative[1],relative[2]])else{return Ok(None)};
            rotation::mul(qnormalize(to.rotation)?,[axis[0],axis[1],axis[2],relative[3]])
        },
        "translation"=>{
            let (sm,tm)=ch.metric.ok_or("E_BINDING: original cubic translation metric")?;
            let Some(axis)=ch.axes.vector(scale(sub(v,from.translation),1./sm))else{return Ok(None)};
            let actual=travel::compose(to.translation,tm,axis)?;[actual[0],actual[1],actual[2],0.]
        },
        "scale"=>{
            let ratio=std::array::from_fn(|k|v[k]/from.scale[k]);let Some(stretch)=ch.axes.stretch(ratio)else{return Ok(None)};
            [to.scale[0]*stretch[0],to.scale[1]*stretch[1],to.scale[2]*stretch[2],0.]
        },_=>return Ok(None)
    };
    Ok(out.iter().all(|v|v.is_finite()&&v.abs()<=f64::from(f32::MAX)).then_some(out))
}
fn regular_cubic_controls(path:&str,points:[[f64;4];4],to:Local)->bool{
    if points.iter().flatten().any(|v|!v.is_finite()){return false;}
    if path=="rotation"{
        // One strict open hemisphere for the four Bernstein controls
        // certifies a nonzero raw quaternion throughout the interval. This
        // is sufficient, not necessary; preserve the verified frame result
        // rather than guess if the curve approaches a singular orientation.
        let Ok(axis)=qnormalize(points[0])else{return false;};
        points.iter().all(|p|{let n=p.iter().fold(0f64,|z,v|z.hypot(*v));let along=axis.iter().zip(p).map(|(a,z)|a*z).sum::<f64>();n>0.&&along>AXIS_EPS*n})
    }else if path=="scale"{points.iter().all(|p|(0..3).all(|k|p[k]!=0.&&p[k].is_sign_positive()==to.scale[k].is_sign_positive()))}else{true}
}
fn cubic_portable(ch:&Channel,from:Local,to:Local,lo:f64,hi:f64,duration:f64,b:&mut Numeric,c:&AtomicBool)->Result<Option<Track>>{
    if ch.times.is_empty()||lo>f64::from(ch.times[0])||hi<f64::from(*ch.times.last().unwrap())||hi<=lo||duration<=0.{return Ok(None);}
    let sample_count=match &ch.samples{Samples::Rotation(v)=>v.len(),Samples::Translation(v)|Samples::Scale(v)=>v.len()};
    if ch.times.len().checked_mul(3)!=Some(sample_count)||ch.times.windows(2).any(|p|p[0]>=p[1]){return Ok(None);}
    let capacity=ch.times.len().checked_add(2).ok_or("E_LIMIT: actual cubic TRS source events")?;
    b.reserve((capacity as u64).checked_mul(8).ok_or("E_LIMIT: actual cubic TRS source events")?)?;
    let mut source_times=Vec::new();source_times.try_reserve_exact(capacity)?;source_times.push(lo);source_times.extend(ch.times.iter().map(|&v|f64::from(v)).filter(|&v|v>lo&&v<hi));source_times.push(hi);
    let width=ch.track.width;let count=source_times.len();
    if !matches!(width,3|4){return Ok(None);}
    let extent=count.checked_mul(width).and_then(|n|n.checked_mul(3)).ok_or("E_LIMIT: actual cubic TRS curve extent")?;
    b.reserve((count as u64).checked_mul(96).and_then(|n|n.checked_add((extent as u64).checked_mul(4)?)).ok_or("E_LIMIT: actual cubic TRS curve residency")?)?;
    let mut track=Track{node:ch.track.node,path:ch.track.path,times:Vec::new(),values:Vec::new(),width};track.times.try_reserve_exact(count)?;track.values.try_reserve_exact(extent)?;track.values.resize(extent,0.);
    let mut centers=Vec::<[f64;4]>::new();centers.try_reserve_exact(count)?;
    let first=f64::from(ch.times[0]);let last=f64::from(*ch.times.last().unwrap());
    let key=|time:f64|->Option<usize>{if time<=first{Some(0)}else if time>=last{Some(ch.times.len()-1)}else{ch.times.binary_search_by(|v|f64::from(*v).total_cmp(&time)).ok()}};
    for (row,&time)in source_times.iter().enumerate(){b.charge(128,c)?;
        let clock=clock_portable((time-lo)/(hi-lo)*duration,false);if !clock.is_finite()||track.times.last().is_some_and(|&v|clock<=v){return Ok(None)}
        let Some(i)=key(time)else{return Ok(None)};let Some(center)=cubic_control(ch,from,to,cubic_key(ch,i,1))?else{return Ok(None)};
        if track.path=="rotation"{let magnitude=center.iter().fold(0f64,|z,v|z.hypot(*v));if (magnitude-1.).abs()>AXIS_EPS{return Ok(None)}}
        track.times.push(clock);for k in 0..width{track.values[(3*row+1)*width+k]=center[k]as f32;}centers.push(center);
    }
    for (row,pair)in source_times.windows(2).enumerate(){b.charge(256,c)?;
        let a=centers[row];let z=centers[row+1];let (p,q)=if pair[1]<=first||pair[0]>=last{(a,z)}else{
            let (Some(i),Some(j))=(key(pair[0]),key(pair[1]))else{return Ok(None)};if j!=i+1{return Ok(None)};
            let dt=(pair[1]-pair[0])/3.;let raw_a=cubic_key(ch,i,1);let raw_z=cubic_key(ch,j,1);let out=cubic_key(ch,i,2);let incoming=cubic_key(ch,j,0);
            let Some(p)=cubic_control(ch,from,to,std::array::from_fn(|k|raw_a[k]+dt*out[k]))?else{return Ok(None)};
            let Some(q)=cubic_control(ch,from,to,std::array::from_fn(|k|raw_z[k]-dt*incoming[k]))?else{return Ok(None)};(p,q)
        };
        if !regular_cubic_controls(track.path,[a,p,q,z],to){return Ok(None);}
        let dt=(f64::from(track.times[row+1])-f64::from(track.times[row]))/3.;if !dt.is_finite()||dt<=0.{return Ok(None)}
        for k in 0..width{let out=((p[k]-a[k])/dt)as f32;let incoming=((z[k]-q[k])/dt)as f32;if !out.is_finite()||!incoming.is_finite(){return Ok(None)}
            track.values[(3*row+2)*width+k]=out;track.values[(3*(row+1))*width+k]=incoming;
        }
        // Float32 serialization may perturb a near-singular source. Check
        // the actual emitted controls, not merely the ideal transformed ones.
        let v=|r:usize,slot:usize|std::array::from_fn::<_,4,_>(|k|if k<width{f64::from(track.values[(r*3+slot)*width+k])}else{0.});
        let a=v(row,1);let z=v(row+1,1);let m=v(row,2);let n=v(row+1,0);
        if !regular_cubic_controls(track.path,[a,std::array::from_fn(|k|a[k]+dt*m[k]),std::array::from_fn(|k|z[k]-dt*n[k]),z],to){return Ok(None);}
    }
    Ok(Some(track))
}
// Retiming a LINEAR source through fixed actual axes preserves Euclidean
// linear interpolation or quaternion great-circle interpolation. Retain
// *all* source breakpoints (including equal-value holds) so motion does
// not start earlier than the original. STEP keeps its own event boundary.
fn preserved_curve(ch:&Channel,sampled:&[[f32;4]],a:&Rig,z:&Rig,lo:f64,hi:f64,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<PortableTrack>>{
    if !matches!(ch.scheme,"LINEAR"|"STEP"|"CUBICSPLINE"){return Ok(None);}
    let duration=(frames-1)as f64/fps as f64;
    let from=a.animated[a.joints[ch.source]].unwrap();let to=z.animated[z.joints[ch.target]].unwrap();
    let track=if ch.scheme=="CUBICSPLINE"{let Some(track)=cubic_portable(ch,from,to,lo,hi,duration,b,c)?else{return Ok(None)};track}else{
    let mut source_times=vec![lo];source_times.extend(ch.times.iter().map(|&v|f64::from(v)).filter(|&v|v>lo&&v<hi));source_times.push(hi);
    b.reserve(source_times.len()as u64*40)?;
    let mut track=Track{node:ch.track.node,path:ch.track.path,times:Vec::new(),values:Vec::new(),width:ch.track.width};
    for &source_time in &source_times{
        b.charge(96,c)?;
        let exact=(source_time-lo)/(hi-lo)*duration;
        let clock=clock_portable(exact,ch.scheme=="STEP"&&source_time<hi);
        if !clock.is_finite()||track.times.last().is_some_and(|&t|clock<=t){return Ok(None);}
        let Some(mut value)=ch.value(from,to,source_time)?else{return Ok(None)};
        if closed&&source_time==hi{
            let first=&sampled[0][..track.width];if !same_values(ch,&value,first){return Ok(None);}value=first.to_vec();
        }
        track.times.push(clock);track.values.extend_from_slice(&value);
    }
    track};
    // Preserve every exact movie presentation and verify every exported
    // segment interior against its original continuous/discrete law.
    for frame in 0..frames{b.charge(128,c)?;let t=frame as f64/fps as f64;
        let value=portable_sample(&track,ch.scheme,t)?;let sample=if closed&&frame==frames-1{0}else{frame};
        if !same_values(ch,&value,&sampled[sample][..track.width]){return Ok(None);}
    }
    for pair in track.times.windows(2){
        let fractions:&[f64]=if ch.scheme=="CUBICSPLINE"{&[0.2,0.5,0.8]}else{&[0.5]};
        for &u in fractions{b.charge(128,c)?;let time=f64::from(pair[0])+(f64::from(pair[1])-f64::from(pair[0]))*u;
            let emitted=portable_sample(&track,ch.scheme,time)?;
            let Some(expected)=source_at(ch,a,z,lo,hi,duration,time)?else{return Ok(None)};
            if !same_values(ch,&emitted,&expected){return Ok(None);}
        }
    }
    Ok(Some(PortableTrack{track,scheme:ch.scheme,qualified:true}))
}
fn apply_sample(z:&Rig,posed:&mut Rig,pose:&mut [Quat],ch:&Channel,values:&[f32])->Result<()>{
    let to=z.animated[z.joints[ch.target]].unwrap();
    if ch.track.path=="rotation"{
        let q=qnormalize(std::array::from_fn(|k|f64::from(values[k])))?;
        pose[ch.target]=qnormalize(qmul(q,[-to.rotation[0],-to.rotation[1],-to.rotation[2],to.rotation[3]]))?;
    }else{
        let mut local=posed.animated[z.joints[ch.target]].unwrap();
        let vector=std::array::from_fn(|k|f64::from(values[k]));
        if ch.track.path=="translation"{local.translation=vector;}
        else if ch.track.path=="scale"{local.scale=vector;}
        else{return Err("E_TYPE: actual portable joint pose channel".into());}
        posed.animated[z.joints[ch.target]]=Some(local);
    }Ok(())
}
fn continuous_skin(accepted:&[(Channel,Vec<[f32;4]>)],morphs:&[morph_transfer::Motion],catalog:Option<&morph_transfer::Catalog>,chosen:&[PortableTrack],a:&Rig,z:&Rig,bank:Option<&skin_quality::SkinQuality>,lo:f64,hi:f64,frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<(usize,usize,usize)>>{
    let duration=(frames-1)as f64/fps as f64;
    let count=chosen.iter().filter(|v|v.qualified).try_fold(frames-1,|sum,v|sum.checked_add(v.track.times.len().saturating_mul(if v.scheme=="CUBICSPLINE"{4}else{2})).ok_or("E_LIMIT: actual editable motion comparison clock"))?;
    b.reserve((count as u64).checked_mul(8).and_then(|v|v.checked_add(z.locals.len()as u64*3072)).ok_or("E_LIMIT: continuous actual rig workset")?)?;
    let mut probes=(0..frames-1).map(|f|(f as f64+0.5)/fps as f64).collect::<Vec<_>>();
    // Also cover sub-frame segments shorter than a movie exposure.
    for v in chosen.iter().filter(|v|v.qualified){
        if v.scheme!="STEP"{probes.extend(v.track.times.iter().map(|&t|f64::from(t)));}
        let fractions:&[f64]=if v.scheme=="CUBICSPLINE"{&[0.2,0.5,0.8]}else{&[0.5]};
        for p in v.track.times.windows(2){for &u in fractions{probes.push(f64::from(p[0])+(f64::from(p[1])-f64::from(p[0]))*u);}}
    }
    probes.sort_by(f64::total_cmp);probes.dedup();
    let mut checked=0usize;let mut vertices=0usize;let mut morph_vertices=0usize;
    for time in probes{
        if time<=0.||time>=duration{continue;}
        b.charge(128,c)?;let mut source=z.clone();let mut emitted=z.clone();let mut source_pose=vec![QID;z.joints.len()];let mut actual_pose=source_pose.clone();
        for ((ch,_),track)in accepted.iter().zip(chosen){
            b.charge(128,c)?;let actual=portable_sample(&track.track,track.scheme,time)?;
            let expected=if track.qualified{let Some(v)=source_at(ch,a,z,lo,hi,duration,time)?else{return Ok(None)};v}else{actual.clone()};
            if !same_values(ch,&actual,&expected){return Ok(None);}
            apply_sample(z,&mut source,&mut source_pose,ch,&expected)?;apply_sample(z,&mut emitted,&mut actual_pose,ch,&actual)?;
        }
        if let Some(bank)=bank{
            let Some(n)=bank.same_transfer(&source,&source_pose,&emitted,&actual_pose,b,c)?else{return Ok(None)};
            // Do not certify a newly collapsing pose just because the
            // authored source itself and candidate agree at sub-frame time.
            if !bank.nonworse(z,&vec![QID;z.joints.len()],&emitted,&actual_pose,b,c)?{return Ok(None);}
            vertices=vertices.checked_add(n).ok_or("E_LIMIT: actual sub-frame skin witness incidence")?;
        }
        if !morphs.is_empty(){
            let catalog=catalog.ok_or("E_INTEGRITY: original morph continuity catalog")?;
            let Some(n)=b.with_live_scope(|b|->Result<Option<usize>>{
                b.reserve(z.locals.len()as u64*256)?;
                let source_world=skin_quality::portable_world(&source,&source_pose,b,c)?;
                let emitted_world=skin_quality::portable_world(&emitted,&actual_pose,b,c)?;
                let mut vertices=0usize;
                for (m,track)in morphs.iter().zip(&chosen[accepted.len()..]){
                    b.charge(m.coefficient_work(),c)?;
                    let actual=portable_sample(&track.track,track.scheme,time)?;
                    let expected=if track.qualified{m.values(lo+(hi-lo)*(time/duration).clamp(0.,1.))?}else{actual.clone()};
                    if !m.agrees(&actual,&expected){return Ok(None);}
                    let Some(n)=m.same_transfer(catalog,&source_world,&emitted_world,&expected,&actual,b,c)?else{return Ok(None)};
                    vertices=vertices.checked_add(n).ok_or("E_LIMIT: actual original morph witness incidence")?;
                }
                Ok(Some(vertices))
            })?else{return Ok(None)};
            morph_vertices=morph_vertices.checked_add(n).ok_or("E_LIMIT: actual morph sub-frame incidence")?;
        }
        checked+=1;
    }
    Ok((checked>0&&(vertices>0||morph_vertices>0)).then_some((checked,vertices,morph_vertices)))
}
fn verify_curve_readback(doc:&gltf::Document,bin:&[u8],chosen:&[PortableTrack],b:&mut Numeric,c:&AtomicBool)->Result<()>{
    let animation=doc.animations().last().ok_or("E_INTEGRITY: actual exported source motion")?;
    if animation.channels().count()!=chosen.len(){return Err("E_INTEGRITY: actual emitted source track incidence".into());}
    for (channel,expected)in animation.channels().zip(chosen){
        b.charge(128,c)?;let track=&expected.track;
        let scheme=match channel.sampler().interpolation(){gltf::animation::Interpolation::Linear=>"LINEAR",gltf::animation::Interpolation::Step=>"STEP",_=>"CUBICSPLINE"};
        let path=match channel.target().property(){gltf::animation::Property::Rotation=>"rotation",gltf::animation::Property::Translation=>"translation",gltf::animation::Property::Scale=>"scale",gltf::animation::Property::MorphTargetWeights=>"weights",_=>"unsupported"};
        if scheme!=expected.scheme||channel.target().node().index()!=track.node||path!=track.path{return Err("E_INTEGRITY: exact serialized source curve binding".into());}
        let reader=channel.reader(|v|if v.index()==0{Some(bin)}else{None});
        let times=reader.read_inputs().ok_or("E_INTEGRITY: original emitted curve keys")?;
        if times.len()!=track.times.len()||times.zip(&track.times).any(|(a,&z)|a.to_bits()!=z.to_bits()){return Err("E_INTEGRITY: serialized source curve clock changed".into());}
        let check=|values:&mut dyn Iterator<Item=f32>|->bool{
            for &v in &track.values{if values.next().is_none_or(|a|a.to_bits()!=v.to_bits()){return false;}}values.next().is_none()
        };
        b.charge((track.times.len()+track.values.len())as u64*8,c)?;
        let equivalent=match reader.read_outputs(){
            Some(gltf::animation::util::ReadOutputs::Rotations(v))=>check(&mut v.into_f32().flatten()),
            Some(gltf::animation::util::ReadOutputs::Translations(v))=>check(&mut v.flatten()),
            Some(gltf::animation::util::ReadOutputs::Scales(v))=>check(&mut v.flatten()),
            Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(v))=>check(&mut v.into_f32()),_=>false,
        };
        if !equivalent{return Err("E_INTEGRITY: serialized source curve values changed".into());}
        // All earlier interior probes and deformed-surface evaluations now
        // bind the exact decoded output clock, interpolation and values.
    }Ok(())
}

enum Stage{Enrolled(Vec<u8>,Value),Complete(Vec<u8>,Value)}
pub(super) fn produce(raw:&[u8],donor:&[u8],requested_clip:Option<usize>,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    // Geometry enrollment and motion construction are independent scratch
    // phases. Retain the output GLB between them, not both parsed scenes,
    // triangle tree and influence fields in the phone's live budget.
    let answer=b.with_live_scope(|b|->Result<(Vec<u8>,Value)>{
        match b.with_live_scope(|b|produce_stage(raw,donor,requested_clip,frames,fps,closed,b,c))?{
            Stage::Complete(output,witness)=>Ok((output,witness)),
            Stage::Enrolled(enrolled,proof)=>{
                b.reserve(enrolled.len()as u64)?;
                b.reserve(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                let enrolled_sha=format!("{:x}",Sha256::digest(&enrolled));
                match b.with_live_scope(|b|produce_stage(&enrolled,donor,requested_clip,frames,fps,closed,b,c))?{
                    Stage::Complete(output,mut witness)=>{
                        witness["motion"]["enrolledTargetSha256"]=json!(enrolled_sha);
                        witness["motion"]["targetSha256"]=proof["originalSha256"].clone();
                        witness["motion"]["sourceSurfaceRigEnrollment"]=proof;
                        Ok((output,witness))
                    },
                    Stage::Enrolled(..)=>Err("E_INTEGRITY: enrolled derivative did not expose actual native skin".into()),
                }
            },
        }
    })?;
    b.reserve(answer.0.len()as u64)?;
    b.reserve(crate::native_program::value_bytes(&answer.1,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(answer)
}
fn produce_stage(raw:&[u8],donor:&[u8],requested_clip:Option<usize>,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Stage>{
    if frames<2||fps==0{return Err("E_CLOCK: actual source retarget duration".into());}
    let target_sha=format!("{:x}",Sha256::digest(raw));let donor_sha=format!("{:x}",Sha256::digest(donor));let same=target_sha==donor_sha;
    let tg=gltf::binary::Glb::from_slice(raw)?;let sg=gltf::binary::Glb::from_slice(donor)?;
    let target_bin=tg.bin.as_deref().ok_or("E_TYPE: actual target embedded GLB")?;
    let donor_bin=sg.bin.as_deref().ok_or("E_TYPE: actual motion source embedded GLB")?;
    let (tdoc,tjson,_)=crate::scene_asset::reopen_editable_glb_document(raw,&tg.json,target_bin,None,b,c)?;
    let (sdoc,sjson,sview)=crate::scene_asset::reopen_editable_glb_document(donor,&sg.json,donor_bin,None,b,c)?;
    let a=Rig::read(&sdoc,&sjson,donor_bin,b,c)?;
    let target_has_morph=tdoc.nodes().any(|n|n.mesh().is_some_and(|m|m.primitives().any(|p|p.morph_targets().any(|t|t.positions().is_some()))));
    // A standalone morph-only target has its own editable basis. Keep
    // the existing pure morph transfer when the selected donor motion
    // has no active skeletal channels. If it does, a real donor surface
    // can supply the missing skin without discarding the target shape
    // keys; the later mixed retarget path qualifies both separately.
    let eligible_motion=sdoc.animations().filter(|clip|clip.channels().any(|ch|
        a.joint_index[ch.target().node().index()].is_some()||morph_transfer::actual_channel(&a,&ch))).collect::<Vec<_>>();
    let ordinal_map=super::original_scene::core_ordinals(&sdoc,&sjson,&sview)?;
    let (clip,source_ordinal)=if let Some(i)=requested_clip{
        let row=rows(&ordinal_map)?.iter().find(|row|row["ordinal"].as_u64()==Some(i as u64)).ok_or("E_SCOPE: selected original scene has no transferable core motion")?;
        let core=index(&row["coreOrdinal"])?;(eligible_motion.iter().find(|r|r.index()==core).ok_or("E_SCOPE: selected original motion clip ordinal")?,i)
    }else if eligible_motion.len()==1{let clip=&eligible_motion[0];let row=rows(&ordinal_map)?.iter().find(|row|row["coreOrdinal"].as_u64()==Some(clip.index()as u64)).ok_or("E_BINDING: selected core clip has no exact original ordinal")?;(clip,index(&row["ordinal"])?)
    }else{return Err("E_SCOPE: choose one actual motion source clip".into());};
    let source_clip=&sjson["animations"][source_ordinal];
    let original_pointers=rows(&source_clip["channels"])?.iter().filter(|ch|ch["target"]["path"]=="pointer").collect::<Vec<_>>();
    // A material/camera/light slot describes the original scene, not an
    // unrelated receiving model. Keep its unresolved correspondence explicit.
    let mut optical_omissions=Vec::new();let mut optical_lo=f64::INFINITY;let mut optical_hi=f64::NEG_INFINITY;
    if !original_pointers.is_empty(){let admitted=sview["materialPointerClips"].as_array().and_then(|v|v.get(source_ordinal)).ok_or("E_CAPABILITY: original optical source has no independent clock admission")?;
        for channel in original_pointers{let path=channel["target"]["extensions"]["KHR_animation_pointer"]["pointer"].as_str().ok_or("E_BINDING: actual original pointer target")?;
            let records=["materialTracks","cameraTracks","punctualLightTracks"].into_iter().flat_map(|k|admitted[k].as_array().into_iter().flatten());
            let mut matching=records.filter(|r|r["path"]==path);let record=matching.next().ok_or("E_CAPABILITY: calibrated or inactive original optics has no transferable ordinary clock")?;
            if matching.next().is_some(){return Err("E_BINDING: ambiguous original optical clock".into());}let clock=rows(&record["times"])?;
            optical_lo=optical_lo.min(finite(clock.first().ok_or("E_CLOCK: original optical clock")?)?);optical_hi=optical_hi.max(finite(clock.last().ok_or("E_CLOCK: original optical clock")?)?);
            optical_omissions.push(json!({"sourceNode":null,"path":"pointer","pointer":path,"reason":"original-scene optical field has no independently established correspondence to the selected receiving model"}));
        }
    }
    let selected_skeletal=clip.channels().any(|ch|
        a.joint_index[ch.target().node().index()].is_some()&&ch.target().property()!=gltf::animation::Property::MorphTargetWeights);
    if tdoc.nodes().all(|n|n.skin().is_none())&&(!target_has_morph||selected_skeletal){
        // Keep all original target geometry, including separate authored
        // morph targets. Infer only the missing donor-supported skin field.
        let (enrolled,proof)=surface_rig::enroll(raw,&tdoc,&tjson,target_bin,&a,&sdoc,donor_bin,b,c)?;
        return Ok(Stage::Enrolled(enrolled,proof));
    }
    let z=Rig::read(&tdoc,&tjson,target_bin,b,c)?;
    let source=Topology::build(&a,&sdoc,b,c)?;let target=Topology::build(&z,&tdoc,b,c)?;
    let map=correspondence(&source,&target,same,b,c)?;
    let mut lo=optical_lo;let mut hi=optical_hi;let mut channels=Vec::new();let mut omitted=optical_omissions;
    let catalogs=if clip.channels().any(|v|morph_transfer::actual_channel(&a,&v)){
        Some((morph_transfer::Catalog::read(&a,&sdoc,donor_bin,b,c)?,morph_transfer::Catalog::read(&z,&tdoc,target_bin,b,c)?))
    }else{None};
    let mut morphs=Vec::<morph_transfer::Motion>::new();let mut morph_nodes=BTreeSet::new();
    let mut seen=BTreeSet::new();
    let src_metric=travel::metric_scales(&sdoc,&a.order.iter().copied().collect(),b,c)?;
    let dst_metric=travel::metric_scales(&tdoc,&z.order.iter().copied().collect(),b,c)?;
    for ch in clip.channels().filter(|ch|a.order.contains(&ch.target().node().index())){
        let node=ch.target().node().index();let reader=ch.reader(|buffer|if buffer.index()==0{Some(donor_bin)}else{None});
        let clock=reader.read_inputs().ok_or("E_CLOCK: original retarget channel time accessor")?;
        b.reserve((clock.len()as u64).checked_mul(4).ok_or("E_LIMIT: actual motion source clock")?)?;
        let times=clock.collect::<Vec<_>>();b.charge(times.len()as u64*16,c)?;
        if times.is_empty()||times.iter().any(|v|!v.is_finite()||*v<0.)||times.windows(2).any(|p|p[0]>=p[1]){
            return Err("E_CLOCK: actual motion source clock order".into());
        }
        lo=lo.min(f64::from(times[0]));hi=hi.max(f64::from(*times.last().unwrap()));
        let prop=ch.target().property();let path=match prop{gltf::animation::Property::Rotation=>"rotation",gltf::animation::Property::Translation=>"translation",
            gltf::animation::Property::Scale=>"scale",gltf::animation::Property::MorphTargetWeights=>"weights"};
        let omit=|reason:&str|json!({"sourceNode":node,"path":path,"reason":reason});
        if path=="weights"{
            if let Some((source,target))=&catalogs{
                let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(output))=reader.read_outputs()else{return Err("E_TYPE: actual original morph weight output".into())};
                let output=output.into_f32();b.reserve((ch.sampler().output().count()as u64).checked_mul(4).ok_or("E_LIMIT: actual source morph coefficient keys")?)?;
                let scheme=match ch.sampler().interpolation(){gltf::animation::Interpolation::Step=>"STEP",gltf::animation::Interpolation::Linear=>"LINEAR",gltf::animation::Interpolation::CubicSpline=>"CUBICSPLINE"};
                if let Some(motion)=morph_transfer::Motion::new(source,target,node,times,output.collect(),scheme,&z.rest,b,c)?{
                    if !morph_nodes.insert(motion.target_node()){return Err("E_BINDING: overlapping source morph transfer target".into());}
                    morphs.push(motion);continue;
                }
            }
            omitted.push(omit("no-unique-physically-corresponding-original-morph-basis"));continue;
        }
        let Some(s)=a.joint_index[node]else{omitted.push(omit("not-an-active-skin-joint"));continue};
        let Some(&t)=map.slots.get(&s)else{omitted.push(omit("source-joint-correspondence-unresolved"));continue};
        if !matches!(path,"rotation"|"translation"|"scale"){omitted.push(omit("no-independent-transfer-law-for-channel"));continue;}
        if !seen.insert((t,path)){return Err("E_BINDING: duplicate original joint channel".into());}
        let axes=match channel_axes(&a,&z,&source,&target,&map,s,t,path=="translation",same,b,c)?{
            Some(v)=>v,None if path=="scale"=>Axes::UniformOnly,
            None=>{omitted.push(omit("no-corresponding-rest-axes"));continue}
        };
        let scheme=match ch.sampler().interpolation(){gltf::animation::Interpolation::Step=>"STEP",gltf::animation::Interpolation::Linear=>"LINEAR",gltf::animation::Interpolation::CubicSpline=>"CUBICSPLINE"};
        let target_node=z.joints[t];let metric=if path=="translation"{
            if let(Some(&sm),Some(&tm))=(src_metric.get(&node),dst_metric.get(&target_node)){Some((sm,tm))}
            else{omitted.push(omit("independent-local-skeleton-metric-unavailable"));continue}
        }else{None};
        let (samples,width)=match reader.read_outputs(){
            Some(gltf::animation::util::ReadOutputs::Rotations(v))if path=="rotation"=>{
                let v=v.into_f32();b.reserve((ch.sampler().output().count()as u64).checked_mul(16).ok_or("E_LIMIT: actual motion source quaternion buffer")?)?;(Samples::Rotation(v.collect()),4)
            },
            Some(gltf::animation::util::ReadOutputs::Translations(v))if path=="translation"=>{
                b.reserve((v.len()as u64).checked_mul(12).ok_or("E_LIMIT: actual motion source travel buffer")?)?;(Samples::Translation(v.collect()),3)
            },
            Some(gltf::animation::util::ReadOutputs::Scales(v))if path=="scale"=>{
                b.reserve((v.len()as u64).checked_mul(12).ok_or("E_LIMIT: actual motion source stretch buffer")?)?;(Samples::Scale(v.collect()),3)
            },_=>return Err("E_TYPE: exact original transform output accessor".into())
        };
        let factor=if scheme=="CUBICSPLINE"{3}else{1};
        let count=match &samples{
            Samples::Rotation(v)=>{if v.iter().flatten().any(|x|!x.is_finite()){return Err("E_NUMERIC: original quaternion channel".into());}v.len()},
            Samples::Translation(v)|Samples::Scale(v)=>{if v.iter().flatten().any(|x|!x.is_finite()){return Err("E_NUMERIC: original vector channel".into());}v.len()},
        };
        b.charge((count as u64).checked_mul(width as u64*8).ok_or("E_LIMIT: actual source key validation")?,c)?;
        if times.len().checked_mul(factor)!=Some(count){return Err("E_SHAPE: actual source motion input/output incidence".into());}
        let track=Track{node:target_node,path,times:Vec::new(),values:Vec::new(),width};
        channels.push(Channel{source:s,target:t,axes,times,scheme,samples,metric,track});
    }
    if !lo.is_finite()||!hi.is_finite()||hi<=lo{return Err("E_CLOCK: actual complete donor motion extent".into());}
    // Probe each actual source channel across the requested output clock.
    // Axial-only transfers with unsupported components stay absent for the
    // entire track, not a mixture of made-up and observed local motion.
    let mut accepted=Vec::new();
    b.reserve((channels.len()as u64).checked_mul(frames as u64).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: actual preflight pose workset")?)?;
    for ch in channels{
        let from=a.animated[a.joints[ch.source]].unwrap();let to=z.animated[z.joints[ch.target]].unwrap();
        if !ch.stretch_supported_from_original_keys(from,to,b,c)?{
            omitted.push(json!({"sourceNode":a.joints[ch.source],"path":ch.track.path,"reason":"source-stretch-not-an-invertible-diagonal-law-in-observed-target-frame"}));continue;
        }
        let mut complete=true;let mut sampled=Vec::<[f32;4]>::new();sampled.try_reserve_exact(frames)?;
        for frame in 0..frames{b.charge(96,c)?;let phase=frame as f64/(frames-1)as f64;
            let Some(v)=ch.value(from,to,lo+(hi-lo)*phase)?else{complete=false;break;};
            let mut packed=[0.;4];packed[..v.len()].copy_from_slice(&v);sampled.push(packed);
        }
        if !complete{omitted.push(json!({"sourceNode":a.joints[ch.source],"path":ch.track.path,"reason":"unresolved-motion-components-in-observed-rest-frame"}));continue;}
        if closed {
            let from=&sampled.first().unwrap()[..ch.track.width];let to=&sampled.last().unwrap()[..ch.track.width];
            let agrees=if ch.track.path=="rotation"{from.iter().zip(to).map(|(a,z)|f64::from(*a)*f64::from(*z)).sum::<f64>().abs()>=1.-AXIS_EPS}
                else{from.iter().zip(to).all(|(a,z)|(f64::from(*a)-f64::from(*z)).abs()<=AXIS_EPS*f64::from(a.abs().max(z.abs())).max(f64::MIN_POSITIVE))};
            if !agrees{return Err("E_EVIDENCE: the selected original retarget channels are not closed; choose finite playback".into());}
        }
        accepted.push((ch,sampled));
    }
    if accepted.is_empty()&&morphs.is_empty(){return Err("E_EVIDENCE: no actual original motion channels with supported rest-frame or morph-basis transfer".into());}
    b.reserve((accepted.len()as u64).checked_mul(frames as u64).and_then(|n|n.checked_mul(40)).ok_or("E_LIMIT: actual retarget key workset")?)?;
    let bank=skin_quality::SkinQuality::read_with_static_morphs(&z,&tdoc,target_bin,&morph_nodes,b,c)?;
    let rest=vec![QID;z.joints.len()];b.reserve((z.locals.len()as u64).checked_mul(1536).ok_or("E_LIMIT: actual retarget pose hierarchy")?)?;
    let mut posed=z.clone();let mut checked=0usize;let mut moved=false;let mut first_values=BTreeMap::<(usize,&str),Vec<f32>>::new();
    let mut morph_checks=0usize;let mut morph_faces=0usize;
    for m in &morphs{
        b.reserve((m.track.width as u64+1).checked_mul(frames as u64).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: original target morph frame workset")?)?;
        if closed{
            let a=m.values(lo)?;let z=m.values(hi)?;
            if a.iter().zip(&z).any(|(&a,&z)|(f64::from(a)-f64::from(z)).abs()>AXIS_EPS*f64::from(a.abs().max(z.abs())).max(f64::MIN_POSITIVE)){
                return Err("E_EVIDENCE: selected original morph track is not closed; choose finite playback".into());
            }
        }
    }
    for frame in 0..frames{
        let sample=if closed&&frame==frames-1{0}else{frame};
        let mut pose=rest.clone();
        for (ch,values) in &mut accepted{
            b.charge(128,c)?;
            let values=&values[sample][..ch.track.width];
            let first=first_values.entry((ch.target,ch.track.path)).or_insert_with(||values.to_vec());
            apply_sample(&z,&mut posed,&mut pose,ch,values)?;
            if ch.track.path=="rotation"{moved|=first.as_slice()!=values&&first.iter().zip(values).any(|(a,z)|*a!= -*z);}
            else{moved|=first.as_slice()!=values;}
            ch.track.push(frame,fps,values,frame+1==frames)?;
        }
        if let Some(bank)=bank.as_ref(){
            if !bank.nonworse(&z,&rest,&posed,&pose,b,c)?{return Err("E_EVIDENCE: original motion transfer introduced an independently checked skinned-face collapse".into());}
            checked+=1;
        }
        if !morphs.is_empty(){
            let (_,target)=catalogs.as_ref().ok_or("E_INTEGRITY: original morph correspondence catalog")?;
            b.with_live_scope(|b|->Result<()>{
                b.reserve(z.locals.len()as u64*128)?;
                let world=skin_quality::portable_world(&posed,&pose,b,c)?;
                let time=lo+(hi-lo)*sample as f64/(frames-1)as f64;
                for m in &mut morphs{
                    b.charge(m.coefficient_work(),c)?;
                    let values=m.values(time)?;
                    let first=first_values.entry((m.target_node(),"weights")).or_insert_with(||values.clone());
                    moved|=first!=&values;
                    let Some(faces)=m.verify(target,&world,&values,b,c)?else{return Err("E_EVIDENCE: original morph transfer introduced a collapsed actual target surface".into())};
                    morph_checks+=1;morph_faces=morph_faces.checked_add(faces).ok_or("E_LIMIT: actual morph surface evidence incidence")?;
                    m.track.push(frame,fps,&values,frame+1==frames)?;
                }Ok(())
            })?;
        }
    }
    // Continuous editing is optional evidence-driven qualification, never
    // a requirement to disable the already-verified exact frame result.
    let full_work=b.max_work;
    b.max_work=b.work.saturating_add(full_work.saturating_sub(b.work)/2);
    let alternative=b.with_live_scope(|b|->Result<Option<(Vec<PortableTrack>,usize,usize,usize)>>{
        let bank=bank.as_ref();
        let catalog=catalogs.as_ref().map(|(_,target)|target);
        if !accepted.is_empty(){
            if morphs.is_empty()&&bank.is_none(){return Ok(None);}
            if !morphs.is_empty()&&!catalog.is_some_and(|v|v.covers_combined_skin(&z,&tdoc,&morphs,bank.is_some())){return Ok(None);}
        }
        let mut chosen=Vec::new();
        for (ch,sampled)in &accepted{
            let portable=preserved_curve(ch,sampled,&a,&z,lo,hi,frames,fps,closed,b,c)?;
            if let Some(track)=portable{chosen.push(track);}else{
                b.reserve((ch.track.times.len()+ch.track.values.len())as u64*4+128)?;
                chosen.push(PortableTrack{track:ch.track.clone(),scheme:"STEP",qualified:false});
            }
        }
        for m in &morphs{
            if let Some((track,scheme))=m.preserved_curve(lo,hi,frames,fps,closed,b,c)?{
                chosen.push(PortableTrack{track,scheme,qualified:true});
            }else{
                b.reserve((m.track.times.len()+m.track.values.len())as u64*4+128)?;
                chosen.push(PortableTrack{track:m.track.clone(),scheme:"STEP",qualified:false});
            }
        }
        if !chosen.iter().any(|v|v.qualified){return Ok(None);}
        if !moved{
            let mut observed=false;for track in &chosen{observed|=qualified_track_moves(track,b,c)?;}
            if !observed{return Ok(None)}
        }
        let Some((midpoints,vertices,morph_vertices))=continuous_skin(&accepted,&morphs,catalog,&chosen,&a,&z,bank,lo,hi,frames,fps,b,c)?else{return Ok(None)};
        Ok(Some((chosen,midpoints,vertices,morph_vertices)))
    });
    b.max_work=full_work;
    let alternative=match alternative{
        Ok(v)=>v,
        Err(e) if e.to_string().contains("E_BUDGET:")=>None,
        Err(e)=>return Err(e),
    };
    if !moved&&alternative.is_none(){return Err("E_EVIDENCE: actual transferred channels contain no qualified changing motion".into());}
    let mut applied=accepted.iter().enumerate().map(|(i,(ch,_))|{
        let qualified=alternative.as_ref().map(|v|&v.0[i]);
        json!({"sourceNode":a.joints[ch.source],"targetNode":z.joints[ch.target],"path":ch.track.path,
            "frameBasis":ch.axes.label(),"originalInterpolation":ch.scheme,"originalKeyCount":ch.times.len(),
            "exportedInterpolation":qualified.map_or("STEP",|v|v.scheme),
            "originalCurveClockQualified":qualified.is_some_and(|v|v.qualified)})
    }).collect::<Vec<_>>();
    applied.extend(morphs.iter().enumerate().map(|(i,m)|{
        let actual=alternative.as_ref().map(|v|&v.0[accepted.len()+i]);
        m.evidence(actual.map_or("STEP",|v|v.scheme),actual.is_some_and(|v|v.qualified))
    }));
    let (output,continuous)=if let Some((chosen,midpoints,vertices,morph_vertices))=alternative{
        let bytes=chosen.iter().try_fold(0u64,|sum,v|sum.checked_add((v.track.times.len()+v.track.values.len())as u64*4+128).ok_or("E_LIMIT: qualified source curve retention"))?;
        b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: serialized source curve retention")?)?;
        let linear=chosen.iter().filter(|v|v.scheme=="LINEAR").map(|v|(v.track.node,v.track.path)).collect::<BTreeSet<_>>();
        let cubic=chosen.iter().filter(|v|v.scheme=="CUBICSPLINE").map(|v|(v.track.node,v.track.path)).collect::<BTreeSet<_>>();
        let tracks=chosen.iter().map(|v|v.track.clone()).collect::<Vec<_>>();
        let output=append_tracks_named_modes(raw,&tdoc,&tjson,target_bin,&z,tracks,&linear,&cubic,b,c,
            |actual,bin,b,c|verify_curve_readback(actual,bin,&chosen,b,c),"Asterion E04 observed motion")?;
        let events=chosen.iter().filter(|v|v.qualified&&v.scheme=="STEP").count();
        (output,json!({"schema":"asterion.e04-source-curve-continuity/1","linearTracks":linear.len(),"cubicMorphTracks":cubic.iter().filter(|(_,path)|*path=="weights").count(),"cubicSceneTracks":cubic.len(),"cubicJointTracks":cubic.iter().filter(|(_,path)|*path!="weights").count(),"exactDiscreteTracks":events,
            "actualSubFrameChecks":midpoints,"actualSkinnedVertexChecks":vertices,"actualMorphVertexChecks":morph_vertices,"serializedKeysAndInterpolationVerified":true,
            "sourceCurveAndSkinCompared":true,"sampledFallbackTracks":chosen.iter().filter(|v|!v.qualified).count()}))
    }else{
        let mut tracks=accepted.into_iter().map(|(ch,_)|ch.track).collect::<Vec<_>>();
        tracks.extend(morphs.into_iter().map(|m|m.track));
        (append_tracks(raw,&tdoc,&tjson,target_bin,&z,tracks,b,c)?,json!({"schema":"asterion.e04-source-curve-continuity/1",
            "linearTracks":0,"exactDiscreteTracks":0,"actualSubFrameChecks":0,"actualSkinnedVertexChecks":0,
            "serializedKeysAndInterpolationVerified":false,"sourceCurveAndSkinCompared":false,"exactSampledFrameFallback":true}))
    };
    let pairs=map.slots.iter().map(|(&s,&t)|json!({"sourceNode":a.joints[s],"targetNode":z.joints[t],"evidence":map.evidence[&s]})).collect::<Vec<_>>();
    Ok(Stage::Complete(output,json!({"rig":z.description(),"motion":{"schema":SCHEMA,"targetSha256":target_sha,"donorSha256":donor_sha,"originalClipOrdinal":source_ordinal,
        "originalClipName":clip.name(),"originalSeconds":[lo,hi],"sourceJointCount":source.parents.len(),"targetJointCount":target.parents.len(),
        "jointCorrespondences":pairs,"transferredChannels":applied,"unresolvedOriginalChannels":omitted,"actualCheckedSkinSamples":checked,
        "editableContinuity":continuous,"actualMorphPresentationChecks":morph_checks,"actualMorphFaceChecks":morph_faces,
        "unmappedTargetJointsRetained":true,"originalGeometryMaterialAndBindPreserved":true,"rasterIkUsed":false,
        "sourceAuthoredMotion":true,"independentCaptureClaimed":false,"independentMotionQualityVerified":false}})))
}

#[cfg(test)]mod tests{
    use super::*;
    fn topology(names:Vec<Option<&str>>,parents:Vec<Option<usize>>,points:Vec<Vec3>)->Topology{
        let n=parents.len();let mut children=vec![vec![];n];let mut roots=vec![];let mut end=(1..=n).collect::<Vec<_>>();
        let mut shapes=vec![String::new();n];
        for(i,&p)in parents.iter().enumerate(){if let Some(p)=p{children[p].push(i)}else{roots.push(i)}}
        for i in (0..n).rev(){let mut signatures=children[i].iter().map(|&j|{end[i]=end[i].max(end[j]);shapes[j].clone()}).collect::<Vec<_>>();signatures.sort();shapes[i]=format!("({})",signatures.join(","));}
        Topology{parents,children,roots,end,shape:shapes,names:names.into_iter().map(|v|v.map(str::to_owned)).collect(),points}
    }
    #[test]fn independent_actual_cubic_rotation_and_travel_preserve_unseen_rest_charts()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<28,1<<32);
        // Independent, CC0 Khronos InterpolationTest: use actual original
        // decoded centers/tangents. Its singular authored scale is an honest
        // negative for cross-skin transfer, not silently replaced.
        let raw=include_bytes!("../../../../app/src/main/assets/asterion/geometry-neutral-originals-v1/InterpolationTest.glb");
        let model=gltf::binary::Glb::from_slice(raw)?;let parsed=gltf::Gltf::from_slice(raw)?;let bin=model.bin.as_deref().unwrap();
        let basis_source=basis([1.,0.,0.],[0.,1.,0.]).unwrap();let mut positives=0;let mut singular=0;let mut probes=0;let mut worst=0f64;let mut baseline_error=0f64;
        for clip in parsed.animations(){for source in clip.channels(){if source.sampler().interpolation()!=gltf::animation::Interpolation::CubicSpline{continue;}
            let (t,r,s)=source.target().node().transform().decomposed();let from=Local{translation:t.map(f64::from),rotation:r.map(f64::from),scale:s.map(f64::from)};
            let reader=source.reader(|_|Some(bin));let times=reader.read_inputs().unwrap().collect::<Vec<_>>();
            let (path,width,samples)=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Rotations(v)=>("rotation",4,Samples::Rotation(v.into_f32().collect())),
                gltf::animation::util::ReadOutputs::Translations(v)=>("translation",3,Samples::Translation(v.collect())),gltf::animation::util::ReadOutputs::Scales(v)=>("scale",3,Samples::Scale(v.collect())),_=>continue};
            let mut ch=Channel{source:0,target:0,axes:Axes::Same,times,scheme:"CUBICSPLINE",samples,metric:(path=="translation").then_some((2.,0.7)),track:Track{node:0,path,width,times:vec![],values:vec![]}};
            for k in 0..24{let angle=(k as f64+0.173)*0.239;let q=qstep([1.,2.1,3.],angle);let inverse=[-q[0],-q[1],-q[2],q[3]];
                let rotate=|v:Vec3|{let v=rotation::mul(rotation::mul(q,[v[0],v[1],v[2],0.]),inverse);[v[0],v[1],v[2]]};
                ch.axes=Axes::Full(basis_source,basis(rotate([1.,0.,0.]),rotate([0.,1.,0.])).unwrap());let to=Local{translation:[0.3,-0.2,0.8],rotation:qstep([1.,2.,3.],angle),scale:[1.1,0.9,1.3]};
                if path=="scale"{assert!(!ch.stretch_supported_from_original_keys(from,to,&mut b,&c)?);assert!(cubic_portable(&ch,from,to,0.,2.7,1.31,&mut b,&c)?.is_none());singular+=1;continue;}
                let track=cubic_portable(&ch,from,to,0.,2.7,1.31,&mut b,&c)?.expect("actual non-singular cubic source should survive an independent full chart");
                assert_eq!(track.times.len(),6);let held=[0.,0.655,1.31].into_iter().map(|t|ch.value(from,to,2.7*t/1.31).map(Option::unwrap)).collect::<Result<Vec<_>>>()?;
                for i in 0..=1000{let t=1.31*i as f64/1000.;let expected=ch.value(from,to,2.7*t/1.31)?.unwrap();let actual=portable_sample(&track,"CUBICSPLINE",t)?;
                    assert!(same_values(&ch,&actual,&expected),"actual cubic trajectory {path} at {t}");
                    let discrepancy=|a:&[f32],z:&[f32]|if path=="rotation"{let a=a.iter().map(|v|f64::from(*v)).collect::<Vec<_>>();let z=z.iter().map(|v|f64::from(*v)).collect::<Vec<_>>();
                        let plus=a.iter().zip(&z).map(|(x,y)|(x+y).powi(2)).sum::<f64>();let minus=a.iter().zip(&z).map(|(x,y)|(x-y).powi(2)).sum::<f64>();plus.min(minus).sqrt()}
                        else{a.iter().zip(z).map(|(a,z)|(f64::from(*a)-f64::from(*z)).abs()/f64::from(a.abs().max(z.abs())).max(1.)).fold(0.,f64::max)};
                    worst=worst.max(discrepancy(&actual,&expected));let held_index=if t>=1.31{2}else if t>=0.655{1}else{0};baseline_error=baseline_error.max(discrepancy(&held[held_index],&expected));probes+=1;
                }positives+=1;
            }
        }}
        assert_eq!((positives,singular),(48,24));assert!(baseline_error>0.1&&worst<AXIS_EPS*4.);eprintln!("independent authored cubic TRS: {positives} rotation/travel chart transfers, {singular} singular stretch rejections, {probes} held subframe comparisons; baseline {baseline_error:.9}, actual {worst:.9}");Ok(())
    }
    #[test]fn cubic_controls_reject_hidden_axis_and_rotation_singularities_and_radial_motion()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<22);
        let rest=Local{translation:ZERO,rotation:QID,scale:[1.;3]};let mut ch=Channel{source:0,target:0,axes:Axes::Axial([1.,0.,0.],[0.,1.,0.]),times:vec![0.,1.],scheme:"CUBICSPLINE",samples:Samples::Translation(vec![[0.;3],[0.;3],[0.,1.,0.],[0.;3],[1.,0.,0.],[0.;3]]),metric:Some((1.,1.)),track:Track{node:0,path:"translation",times:vec![],values:vec![],width:3}};
        assert!(cubic_portable(&ch,rest,rest,0.,1.,1.,&mut b,&c)?.is_none());
        ch.axes=Axes::Same;ch.track.path="rotation";ch.track.width=4;ch.metric=None;ch.samples=Samples::Rotation(vec![[0.;4],[0.,0.,0.,1.],[0.;4],[0.;4],[0.,0.,0.,-1.],[0.;4]]);
        assert!(cubic_portable(&ch,rest,rest,0.,1.,1.,&mut b,&c)?.is_none());
        ch.samples=Samples::Rotation(vec![[0.;4],[0.,0.,0.,1.],[0.,0.,0.,2.],[0.,0.,0.,-2.],[0.,0.,0.,1.],[0.;4]]);
        let track=cubic_portable(&ch,rest,rest,0.,1.,1.,&mut b,&c)?.unwrap();assert!(!qualified_track_moves(&PortableTrack{track,scheme:"CUBICSPLINE",qualified:true},&mut b,&c)?);Ok(())
    }
    #[test]fn different_ordinals_and_labels_map_actual_rest_topology()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<20);
        let a=topology(vec![None,None,None,None],vec![None,Some(0),Some(1),Some(0)],vec![[0.,0.,0.],[1.,0.,0.],[2.,1.,0.],[0.,1.,0.]]);
        let z=topology(vec![Some("body"),Some("other"),Some("branch"),None],vec![None,Some(0),Some(0),Some(2)],vec![[2.,2.,0.],[2.,5.,0.],[4.,2.,0.],[5.,4.,0.]]);
        let m=correspondence(&a,&z,false,&mut b,&c)?;
        assert_eq!(m.slots,BTreeMap::from([(0,0),(1,2),(2,3),(3,1)]));
        Ok(())
    }
    #[test]fn symmetric_unanchored_branches_do_not_invent_identity()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<20);
        let a=topology(vec![None,None,None],vec![None,Some(0),Some(0)],vec![[0.,0.,0.],[1.,0.,0.],[-1.,0.,0.]]);
        let z=topology(vec![None,None,None],vec![None,Some(0),Some(0)],vec![[0.,0.,0.],[0.,1.,0.],[0.,-1.,0.]]);
        assert_eq!(correspondence(&a,&z,false,&mut b,&c)?.slots,BTreeMap::from([(0,0)]));Ok(())
    }
    #[test]fn local_stretch_transfer_respects_observed_eigenspaces(){
        let a=basis([1.,0.,0.],[0.,1.,0.]).unwrap();let z=basis([0.,1.,0.],[-1.,0.,0.]).unwrap();
        assert_eq!(Axes::Full(a,z).stretch([2.,3.,1.]),Some([3.,2.,1.]));
        let tilted=basis([1.,1.,0.],[-1.,1.,0.]).unwrap();
        assert!(Axes::Full(a,tilted).stretch([2.,3.,1.]).is_none());
        assert_eq!(Axes::Axial([1.,0.,0.],[0.,1.,0.]).stretch([2.,1.,1.]),Some([1.,2.,1.]));
        assert!(Axes::Axial([1.,0.,0.],[0.,1.,0.]).stretch([2.,1.,3.]).is_none());
        assert_eq!(Axes::UniformOnly.stretch([1.25;3]),Some([1.25;3]));
        assert!(Axes::UniformOnly.stretch([1.,1.,2.]).is_none());
        assert!(Axes::Same.stretch([1.,0.,1.]).is_none());
    }
    #[test]fn geometric_rest_basis_transfers_rotation_axis_and_retains_twist_ambiguity()->Result<()>{
        let a=basis([1.,0.,0.],[0.,1.,0.]).unwrap();let z=basis([0.,1.,0.],[-1.,0.,0.]).unwrap();
        let q=qstep([1.,0.,0.],0.7);
        let actual=Axes::Full(a,z).quaternion(q).unwrap();let wanted=qstep([0.,1.,0.],0.7);
        assert!(actual.iter().zip(wanted).all(|(a,z)|(a-z).abs()<1e-10));
        assert!(Axes::Axial([1.,0.,0.],[0.,1.,0.]).quaternion(qstep([0.,1.,0.],0.7)).is_none());
        Ok(())
    }
}

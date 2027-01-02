//! Event-driven source surface contact nomination for fixed-orientation
//! translation intervals. Separating-axis time overlap nominates probes;
//! only exact transverse pair and actual renderer scene readback provide
//! contact evidence. This does not claim complete swept separation.
use super::*;

struct Sweep{index:usize,low:Vec3,high:Vec3,velocity:Vec3,rigid:bool,tolerance:f64}
fn swept(index:usize,a:Triangle,z:Triangle)->Sweep{
    let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];let mut magnitude=0f64;
    for p in a.into_iter().chain(z){for i in 0..3{low[i]=low[i].min(p[i]);high[i]=high[i].max(p[i]);magnitude=magnitude.max(p[i].abs());}}
    let velocity=sub(z[0],a[0]);
    // Real portable skin and local-channel arithmetic can round equal
    // translations differently at its vertices. Close-to-rigid is usable
    // to *nominate* times only, never to certify a missed collision absent.
    let tolerance=64.*f64::from(f32::EPSILON)*magnitude.max(norm(velocity)).max(f64::MIN_POSITIVE);
    let rigid=(1..3).all(|i|norm(sub(sub(z[i],a[i]),velocity))<=tolerance);
    Sweep{index,low,high,velocity,rigid,tolerance}
}
struct Group{low:Vec3,high:Vec3,rows:Vec<Sweep>}
fn velocity_key(row:&Sweep)->(bool,[u64;3]){
    let portable=row.velocity.map(|v|v as f32 as f64);
    // Two rows sharing this key are provably within their existing
    // near-rigid nomination tolerance of one common translation. Tiny or
    // unrepresentable velocities retain exact binary64 identities instead.
    if portable.iter().all(|v|v.is_finite())&&norm(sub(portable,row.velocity))<=0.25*row.tolerance{
        (true,portable.map(|v|if v==0.{0}else{v.to_bits()}))
    }else{(false,row.velocity.map(|v|if v==0.{0}else{v.to_bits()}))}
}

fn edges(t:Triangle)->[Vec3;3]{[sub(t[1],t[0]),sub(t[2],t[1]),sub(t[0],t[2])]}
fn overlap_window(a:Triangle,z:Triangle,relative:Vec3,b:&mut Numeric,c:&AtomicBool)->Result<Option<[f64;2]>>{
    let e=edges(a);let f=edges(z);let an=cross(e[0],e[1]);let zn=cross(f[0],f[1]);
    if norm(an)==0.||norm(zn)==0.{return Ok(None);}
    let mut axes=Vec::with_capacity(17);axes.extend([an,zn]);
    for x in e{for y in f{axes.push(cross(x,y));}axes.push(cross(an,x));}
    for y in f{axes.push(cross(zn,y));}
    let mut interval=[0f64,1f64];
    for n in axes{b.charge(96,c)?;let length=norm(n);if length==0.{continue;}if !length.is_finite(){return Ok(None);}
        let n=scale(n,1./length);let chart=|t:Triangle|t.map(|p|dot(sub(p,a[0]),n));
        let aa=chart(a);let zz=chart(z);let low=|p:[f64;3]|p.into_iter().fold(f64::INFINITY,f64::min);let high=|p:[f64;3]|p.into_iter().fold(f64::NEG_INFINITY,f64::max);
        let speed=dot(relative,n);let left=low(aa)-high(zz);let right=high(aa)-low(zz);
        if [speed,left,right].iter().any(|v|!v.is_finite()){return Ok(None);}
        // Roundoff only widens this nomination. The exact dyadic predicate
        // later determines the actual positively witnessed crossing.
        let pad=(aa.into_iter().chain(zz).map(f64::abs).fold(0.,f64::max)+speed.abs())*64.*f64::EPSILON;
        let left=left-pad;let right=right+pad;
        if speed==0.{if left>0.||right<0.{return Ok(None);}continue;}
        let (lo,hi)=(left/speed,right/speed);interval[0]=interval[0].max(lo.min(hi));interval[1]=interval[1].min(lo.max(hi));
        if interval[0]>=interval[1]{return Ok(None);}
    }
    Ok(Some(interval))
}
fn affine(a:Triangle,z:Triangle,u:f64)->Triangle{std::array::from_fn(|i|add(a[i],scale(sub(z[i],a[i]),u)))}
/// Sweep-and-prune on all actual endpoint triangle AABBs. Exact geometric
/// evidence on the affine nominee avoids asking the runtime to replay every
/// broad-phase pair. Actual replay is still mandatory for acceptance.
pub(super) fn visit_events(a:&[Triangle],z:&[Triangle],b:&mut Numeric,c:&AtomicBool,mut visit:impl FnMut(f64,&mut Numeric)->Result<bool>)->Result<(usize,bool)>{
    if a.len()!=z.len()||a.is_empty(){return Ok((0,false));}
    b.with_live_scope(|b|{
        b.reserve((a.len()as u64).checked_mul(112).ok_or("E_LIMIT: actual swept face roster")?)?;
        let mut groups=BTreeMap::<(bool,[u64;3]),Group>::new();
        for (i,(&a,&z)) in a.iter().zip(z).enumerate(){b.charge(96,c)?;if a.iter().chain(&z).flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual swept triangle positions".into());}
            let row=swept(i,a,z);if !row.rigid{continue;}let key=velocity_key(&row);
            if !groups.contains_key(&key){b.reserve(256)?;groups.insert(key,Group{low:row.low,high:row.high,rows:Vec::new()});}
            let group=groups.get_mut(&key).unwrap();for k in 0..3{group.low[k]=group.low[k].min(row.low[k]);group.high[k]=group.high[k].max(row.high[k]);}group.rows.push(row);
        }
        let mut groups=groups.into_values().collect::<Vec<_>>();for group in &mut groups{b.charge((group.rows.len()as u64).saturating_mul(1+group.rows.len().ilog2() as u64),c)?;group.rows.sort_unstable_by(|a,z|a.low[0].total_cmp(&z.low[0]).then(a.index.cmp(&z.index)));}
        let mut times=BTreeSet::<u64>::new();
        // Never perform a quadratic same-velocity self pass. Entire disjoint
        // swept moving groups are skipped before face-level broad phase.
        for (g,first) in groups.iter().enumerate(){for second in &groups[g+1..]{b.charge(16,c)?;
            if (0..3).any(|axis|first.high[axis]<second.low[axis]||second.high[axis]<first.low[axis]){continue;}
            let (left,right)=if first.rows.len()<=second.rows.len(){(first,second)}else{(second,first)};
            for p in &left.rows{let limit=right.rows.partition_point(|q|q.low[0]<=p.high[0]);for q in &right.rows[..limit]{b.charge(12,c)?;
                let relative=sub(q.velocity,p.velocity);
                if norm(relative)<=p.tolerance.max(q.tolerance)||(0..3).any(|axis|p.high[axis]<q.low[axis]||q.high[axis]<p.low[axis]){continue;}
            let ai=p.index;let zi=q.index;let Some([lo,hi])=overlap_window(a[ai],a[zi],relative,b,c)?else{continue;};
            // A stable pre-existing transverse crossing does not justify a
            // change. Only nominate new crossing evidence absent at both
            // actual endpoints. Boundary-only seating is allowed.
            if crate::native_geometry::singleton_transverse_contact(a[ai],a[zi],b,c)?||crate::native_geometry::singleton_transverse_contact(z[ai],z[zi],b,c)?{continue;}
            for w in [0.5,0.25,0.75]{let u=lo+(hi-lo)*w;if !(0. ..1.).contains(&u){continue;}
                if crate::native_geometry::singleton_transverse_contact(affine(a[ai],z[ai],u),affine(a[zi],z[zi],u),b,c)?{
                    if times.insert(u.to_bits()){b.reserve(64)?;if visit(u,b)?{return Ok((times.len(),true));}}
                    break;
                }
            }
        }}}}Ok((times.len(),false))
    })
}
#[cfg(test)]fn nominate(a:&[Triangle],z:&[Triangle],b:&mut Numeric,c:&AtomicBool)->Result<Vec<f64>>{
    let mut result=Vec::new();visit_events(a,z,b,c,|t,_|{result.push(t);Ok(false)})?;Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    fn bounds(t:Triangle)->(Vec3,Vec3){let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];for p in t{for k in 0..3{lo[k]=lo[k].min(p[k]);hi[k]=hi[k].max(p[k]);}}(lo,hi)}
    fn actual_crosses(a:&[Triangle],z:&[Triangle],split:usize,u:f64,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        let posed=a.iter().zip(z).map(|(&a,&z)|affine(a,z,u)).collect::<Vec<_>>();
        let before=posed.iter().copied().map(bounds).collect::<Vec<_>>();
        for i in 0..split{for j in split..posed.len(){let (a,z)=before[i];let (p,q)=before[j];if (0..3).any(|k|z[k]<p[k]||q[k]<a[k]){continue;}
            if crate::native_geometry::singleton_transverse_contact(posed[i],posed[j],b,c)?{return Ok(true);}
        }}Ok(false)
    }
    #[test]fn event_nomination_detects_fast_crossing_missed_by_every_quarter_probe()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<28);
        let first=[[-0.1,-0.1,0.],[0.12,-0.1,0.],[0.,0.12,0.]];let moving=[[-0.3,-0.05,-0.08],[-0.3,0.08,-0.02],[-0.3,0.01,0.12]];
        let a=[first,moving];let z=[first,moving.map(|p|add(p,[3.,0.,0.]))];
        for u in [0.,0.25,0.5,0.75,1.]{assert!(!actual_crosses(&a,&z,1,u,&mut b,&c)?);}
        let events=nominate(&a,&z,&mut b,&c)?;assert!(!events.is_empty());let mut observed=false;for t in events{observed|=actual_crosses(&a,&z,1,t,&mut b,&c)?;}assert!(observed);
        let a=[first,moving.map(|p|add(p,[0.,1.,0.]))];let z=[first,a[1].map(|p|add(p,[3.,0.,0.]))];assert!(nominate(&a,&z,&mut b,&c)?.is_empty());Ok(())
    }
    #[test]#[ignore = "requires independent CC0 AnimatedMorphCube, IridescenceSuzanne, Fox and InterpolationTest originals"]
    fn independently_authored_neutral_surfaces_expose_between_frame_translated_crossings()->Result<()>{
        fn triangles(path:&str)->Result<Vec<Triangle>>{
            let raw=std::fs::read(path)?;let parsed=gltf::Gltf::from_slice_without_validation(&raw)?;let bin=parsed.blob.as_ref().ok_or("actual model BIN")?;
            let p=parsed.meshes().flat_map(|m|m.primitives()).filter(|p|p.mode()==gltf::mesh::Mode::Triangles).max_by_key(|p|p.indices().map_or_else(||p.get(&gltf::Semantic::Positions).map_or(0,|v|v.count()),|v|v.count())).ok_or("actual source triangle primitive")?;
            let reader=p.reader(|_|Some(bin));let mut points=reader.read_positions().ok_or("actual source positions")?.map(|p|p.map(f64::from)).collect::<Vec<_>>();
            let ids=if let Some(index)=reader.read_indices(){index.into_u32().map(|n|n as usize).collect::<Vec<_>>()}else{(0..points.len()).collect()};
            let (mut lo,mut hi)=([f64::INFINITY;3],[f64::NEG_INFINITY;3]);for &p in &points{for k in 0..3{lo[k]=lo[k].min(p[k]);hi[k]=hi[k].max(p[k]);}}let center=scale(add(lo,hi),0.5);let extent=norm(sub(hi,lo));if extent<=0.{return Err("actual source geometry extent".into());}
            for p in &mut points{*p=scale(sub(*p,center),0.2/extent);}
            Ok(ids.chunks_exact(3).map(|v|[points[v[0]],points[v[1]],points[v[2]]]).filter(|t|norm(cross(sub(t[1],t[0]),sub(t[2],t[0])))>0.).collect())
        }
        let families=[("ASTERION_TEST_CUBE_GLB","ASTERION_TEST_SUZANNE_GLB"),("ASTERION_TEST_FOX_GLB","ASTERION_TEST_INTERPOLATION_GLB")];let c=AtomicBool::new(false);
        for (one,two)in families{let fixed=triangles(&std::env::var(one)?)?;let moving=triangles(&std::env::var(two)?)?;
            let split=fixed.len();let mut b=Numeric::new(1<<28,1<<32);
            let pose=|offset:Vec3|fixed.iter().copied().chain(moving.iter().map(|t|t.map(|p|add(p,offset)))).collect::<Vec<_>>();let a=pose([-0.3,0.,0.]);let z=pose([2.7,0.,0.]);
            for t in [0.,0.25,0.5,0.75,1.]{assert!(!actual_crosses(&a,&z,split,t,&mut b,&c)?);}
            let mut witness=None;let (n,stopped)=visit_events(&a,&z,&mut b,&c,|t,b|{if actual_crosses(&a,&z,split,t,b,&c)?{witness=Some(t);Ok(true)}else{Ok(false)}})?;
            let t=witness.ok_or("actual source translated transverse crossing was missed")?;assert!(stopped&&t>0.&&t<0.25);
            let event_work=b.work;let a=pose([-0.3,1.,0.]);let z=pose([2.7,1.,0.]);assert!(nominate(&a,&z,&mut b,&c)?.is_empty());
            eprintln!("independent source families {one}+{two}: {split}+{} exact original primitive faces, {n} streamed event probes, actual hidden event phase {t:.9}, quarter probes 0, near-miss events 0, first-event work {event_work}, total charged work {}",moving.len(),b.work);
        }Ok(())
    }
}
